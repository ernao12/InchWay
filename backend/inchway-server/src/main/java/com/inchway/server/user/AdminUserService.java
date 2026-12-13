package com.inchway.server.user;

import cn.dev33.satoken.stp.StpUtil;
import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.common.api.PageResult;
import com.inchway.server.help.HelpService;
import com.inchway.server.system.AuditLog;
import com.inchway.server.volunteer.VolunteerService;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 用户与角色（规划 §7.3 /system/users，P0 简版）：运营和超级管理员能看，只有超级管理员能改角色、停用和启用。
 * 不能改自己；正在服务的志愿者不能停用或改走角色；停用时踢下线。都记审计日志。
 */
@Service
public class AdminUserService {

    static final List<String> VIEW_ROLES = List.of("SUPER_ADMIN", "OPERATOR");

    /** 调用接口的人。 */
    public record Actor(long userId, String role) {
    }

    @Schema(description = "管理端看到的一个用户")
    public record AdminUserView(
            @Schema(description = "用户 ID") long id,
            @Schema(description = "用户名") String username,
            @Schema(description = "显示名") String displayName,
            @Schema(description = "角色") String role,
            @Schema(description = "所属组织 ID", nullable = true) Long orgId,
            @Schema(description = "所属组织名称", nullable = true) String orgName,
            @Schema(description = "ACTIVE 正常 / DISABLED 已停用") String status,
            @Schema(description = "创建时间") OffsetDateTime createdAt,
            @Schema(description = "最近登录时间", nullable = true) OffsetDateTime lastLoginAt) {
    }

    @Schema(description = "改角色")
    public record ChangeRoleRequest(
            @Schema(description = "新角色") @NotNull Role role,
            @Schema(description = "所属组织；处置单位必填，其他角色忽略", nullable = true) Long orgId) {
    }

    private final JdbcClient jdbc;
    private final UserService users;
    private final VolunteerService volunteers;
    private final HelpService help;
    private final AuditLog audit;
    private final Clock clock;

    public AdminUserService(JdbcClient jdbc, UserService users, VolunteerService volunteers, HelpService help,
                            AuditLog audit, Clock clock) {
        this.jdbc = jdbc;
        this.users = users;
        this.volunteers = volunteers;
        this.help = help;
        this.audit = audit;
        this.clock = clock;
    }

    public PageResult<AdminUserView> page(Actor a, Role role, String keyword, int page, int size) {
        if (!VIEW_ROLES.contains(a.role())) {
            throw new BizException(ErrorCode.FORBIDDEN, "用户管理只开放给运营和超级管理员");
        }
        if (page < 1 || size < 1 || size > 100) {
            throw new BizException(ErrorCode.PARAM_INVALID, "page 从 1 开始，size 取 1–100");
        }
        String like = keyword == null || keyword.isBlank() ? null
                : "%" + keyword.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        String where = """
                 WHERE (CAST(:role AS varchar) IS NULL OR u.role = CAST(:role AS varchar))
                   AND (CAST(:kw AS varchar) IS NULL OR u.username ILIKE CAST(:kw AS varchar) ESCAPE '\\'
                        OR u.display_name ILIKE CAST(:kw AS varchar) ESCAPE '\\')
                """;
        List<AdminUserView> rows = jdbc.sql("""
                        SELECT u.id, u.username, u.display_name, u.role, u.org_id, o.name AS org_name, u.status,
                               u.created_at, u.last_login_at
                        FROM sys_user u LEFT JOIN sys_org o ON o.id = u.org_id
                        """ + where + " ORDER BY u.id LIMIT :size OFFSET :offset")
                .param("role", role == null ? null : role.name()).param("kw", like)
                .param("size", size).param("offset", (long) (page - 1) * size)
                .query((rs, i) -> new AdminUserView(rs.getLong("id"), rs.getString("username"),
                        rs.getString("display_name"), rs.getString("role"), rs.getObject("org_id", Long.class),
                        rs.getString("org_name"), rs.getString("status"),
                        rs.getObject("created_at", OffsetDateTime.class),
                        rs.getObject("last_login_at", OffsetDateTime.class)))
                .list();
        long total = jdbc.sql("SELECT count(*) FROM sys_user u" + where)
                .param("role", role == null ? null : role.name()).param("kw", like).query(Long.class).single();
        return new PageResult<>(rows, total);
    }

    @Transactional
    public void changeRole(Actor a, long id, ChangeRoleRequest req, String ip) {
        UserEntity target = editable(a, id);
        Role from = target.roleEnum();
        Role to = req.role();
        Long orgId = null;
        if (to == Role.ORG_HANDLER) {
            if (req.orgId() == null || jdbc.sql("SELECT count(*) FROM sys_org WHERE id = :id").param("id", req.orgId())
                    .query(Long.class).single() == 0) {
                throw new BizException(ErrorCode.PARAM_INVALID, "处置单位账号要选一个存在的组织");
            }
            orgId = req.orgId();
        }
        if (from == Role.VOLUNTEER && to != Role.VOLUNTEER) {
            if (help.isServing(id)) {
                throw conflict("这位志愿者正在服务中，结束后再改角色");
            }
            volunteers.onLeftVolunteer(id, a.userId());
        }
        users.updateRole(id, to, orgId);
        if (to == Role.VOLUNTEER && from != Role.VOLUNTEER) {
            volunteers.ensureApproved(id, a.userId());
        }
        audit.record(a.userId(), "CHANGE_ROLE", "USER", id, ip, clock.instant());
    }

    /** 停用：登录被拒、已有的会话踢下线、志愿者强制下线。 */
    @Transactional
    public void disable(Actor a, long id, String ip) {
        editable(a, id);
        if (help.isServing(id)) {
            throw conflict("这个账号正在提供志愿服务，结束后再停用");
        }
        Instant now = clock.instant();
        users.setStatus(id, "DISABLED");
        StpUtil.logout(id);
        help.forceOffline(id);
        audit.record(a.userId(), "DISABLE_USER", "USER", id, ip, now);
    }

    @Transactional
    public void enable(Actor a, long id, String ip) {
        editable(a, id);
        users.setStatus(id, "ACTIVE");
        audit.record(a.userId(), "ENABLE_USER", "USER", id, ip, clock.instant());
    }

    private UserEntity editable(Actor a, long id) {
        if (!"SUPER_ADMIN".equals(a.role())) {
            throw new BizException(ErrorCode.FORBIDDEN, "只有超级管理员能修改账号");
        }
        if (a.userId() == id) {
            throw conflict("不能修改自己的账号");
        }
        return users.get(id);
    }

    private static BizException conflict(String message) {
        return new BizException(ErrorCode.IDEMPOTENCY_CONFLICT, message);
    }
}
