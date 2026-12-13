package com.inchway.server.volunteer;

import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.common.api.PageResult;
import com.inchway.server.help.HelpService;
import com.inchway.server.help.HelpTypes.NeedType;
import com.inchway.server.system.AuditLog;
import com.inchway.server.user.Role;
import com.inchway.server.user.UserService;
import com.inchway.server.volunteer.VolunteerDtos.AdminView;
import com.inchway.server.volunteer.VolunteerDtos.ApplicationView;
import com.inchway.server.volunteer.VolunteerDtos.ApplyRequest;
import com.inchway.server.volunteer.VolunteerDtos.Status;
import com.inchway.server.volunteer.VolunteerRepository.Row;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 志愿者申请与审核（FR-W10，P0 简版）：公众申请 → 运营或超级管理员审核通过后角色改为志愿者（能用志愿者模式）；
 * 驳回要写原因，申请人可以修改后重新申请；停用时角色改回公众并强制下线，正在服务中的不能停用。
 */
@Service
public class VolunteerService {

    static final List<String> REVIEW_ROLES = List.of("SUPER_ADMIN", "OPERATOR");

    /** 调用接口的人。 */
    public record Actor(long userId, String role) {
    }

    private final VolunteerRepository volunteers;
    private final UserService users;
    private final HelpService help;
    private final AuditLog audit;
    private final Clock clock;

    public VolunteerService(VolunteerRepository volunteers, UserService users, HelpService help, AuditLog audit,
                            Clock clock) {
        this.volunteers = volunteers;
        this.users = users;
        this.help = help;
        this.audit = audit;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 申请（小程序）

    public Optional<ApplicationView> myApplication(long userId) {
        return volunteers.find(userId).map(VolunteerService::applicationView);
    }

    @Transactional
    public ApplicationView apply(Actor a, ApplyRequest req) {
        if (Role.VOLUNTEER.name().equals(a.role())) {
            throw conflict("你已经是志愿者了");
        }
        if (!Role.PUBLIC.name().equals(a.role())) {
            throw new BizException(ErrorCode.FORBIDDEN, "只有公众账号可以申请成为志愿者");
        }
        String intro = req.intro() == null || req.intro().isBlank() ? null : req.intro().trim();
        Instant now = clock.instant();
        Optional<Row> existing = volunteers.find(a.userId());
        if (existing.isEmpty()) {
            try {
                volunteers.insertPending(a.userId(), req.skills(), intro, now);
            } catch (DuplicateKeyException e) {
                throw conflict("申请已经提交过了，请刷新");
            }
        } else {
            Row r = existing.get();
            if (r.status() == Status.SUSPENDED) {
                throw conflict("你的志愿者资格已被停用，请联系平台运营");
            }
            if (r.status() == Status.APPROVED) {
                throw conflict("申请已经通过了");
            }
            if (!volunteers.reapply(a.userId(), r.version(), req.skills(), intro, now)) {
                throw conflict("申请状态已变化，请刷新");
            }
        }
        return applicationView(load(a.userId()));
    }

    // ---------------------------------------------------------------- 审核（管理端）

    public PageResult<AdminView> list(Actor a, Status status, int page, int size) {
        requireReviewer(a);
        if (page < 1 || size < 1 || size > 100) {
            throw new BizException(ErrorCode.PARAM_INVALID, "page 从 1 开始，size 取 1–100");
        }
        List<AdminView> rows = volunteers.page(status, page, size).stream().map(VolunteerService::adminView).toList();
        return new PageResult<>(rows, volunteers.count(status));
    }

    /** 通过（待审核），或恢复已停用的资格；角色改为志愿者。 */
    @Transactional
    public AdminView approve(Actor a, long userId, String ip) {
        requireReviewer(a);
        Row r = load(userId);
        if (r.status() != Status.PENDING && r.status() != Status.SUSPENDED) {
            throw conflict("只有待审核或已停用的申请能通过");
        }
        if (!Role.PUBLIC.name().equals(r.role()) && !Role.VOLUNTEER.name().equals(r.role())) {
            throw conflict("这个账号现在是 " + r.role() + "，不能设为志愿者");
        }
        Instant now = clock.instant();
        if (!volunteers.review(userId, r.version(), List.of(Status.PENDING, Status.SUSPENDED), Status.APPROVED,
                a.userId(), null, now)) {
            throw conflict("申请状态已变化，请刷新");
        }
        users.updateRole(userId, Role.VOLUNTEER, null);
        audit.record(a.userId(), "APPROVE_VOLUNTEER", "USER", userId, ip, now);
        return adminView(load(userId));
    }

    @Transactional
    public AdminView reject(Actor a, long userId, String comment, String ip) {
        requireReviewer(a);
        if (comment == null || comment.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "驳回要写明原因，申请人会看到");
        }
        Row r = load(userId);
        Instant now = clock.instant();
        if (r.status() != Status.PENDING || !volunteers.review(userId, r.version(), List.of(Status.PENDING),
                Status.REJECTED, a.userId(), comment.trim(), now)) {
            throw conflict("只有待审核的申请能驳回");
        }
        audit.record(a.userId(), "REJECT_VOLUNTEER", "USER", userId, ip, now);
        return adminView(load(userId));
    }

    /** 停用：角色改回公众并强制下线；正在服务中的要等服务结束。 */
    @Transactional
    public AdminView suspend(Actor a, long userId, String comment, String ip) {
        requireReviewer(a);
        Row r = load(userId);
        if (r.status() != Status.APPROVED) {
            throw conflict("只有已通过的志愿者能停用");
        }
        if (help.isServing(userId)) {
            throw conflict("这位志愿者正在服务中，结束后再停用");
        }
        Instant now = clock.instant();
        String reason = comment == null || comment.isBlank() ? null : comment.trim();
        if (!volunteers.review(userId, r.version(), List.of(Status.APPROVED), Status.SUSPENDED, a.userId(), reason,
                now)) {
            throw conflict("申请状态已变化，请刷新");
        }
        if (Role.VOLUNTEER.name().equals(r.role())) {
            users.updateRole(userId, Role.PUBLIC, null);
        }
        help.forceOffline(userId);
        audit.record(a.userId(), "SUSPEND_VOLUNTEER", "USER", userId, ip, now);
        return adminView(load(userId));
    }

    // ---------------------------------------------------------------- 角色变化时同步资格

    /** 账号直接设为志愿者时（演示账号、管理员改角色），资格记为已通过。 */
    public void ensureApproved(long userId, Long reviewerId) {
        volunteers.upsertApproved(userId, reviewerId, clock.instant());
    }

    /** 管理员把角色从志愿者改走时，资格停用并强制下线。 */
    public void onLeftVolunteer(long userId, long reviewerId) {
        volunteers.suspendIfApproved(userId, reviewerId, "角色已改为其他类型", clock.instant());
        help.forceOffline(userId);
    }

    // ---------------------------------------------------------------- 辅助

    private Row load(long userId) {
        return volunteers.find(userId).orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "没有这个人的志愿者申请"));
    }

    private static void requireReviewer(Actor a) {
        if (!REVIEW_ROLES.contains(a.role())) {
            throw new BizException(ErrorCode.FORBIDDEN, "志愿者审核只开放给运营和超级管理员");
        }
    }

    private static BizException conflict(String message) {
        return new BizException(ErrorCode.IDEMPOTENCY_CONFLICT, message);
    }

    private static List<String> labels(List<NeedType> skills) {
        return skills.stream().map(NeedType::label).toList();
    }

    private static ApplicationView applicationView(Row r) {
        return new ApplicationView(r.status(), r.skills(), labels(r.skills()), r.intro(), r.appliedAt(), r.reviewedAt(),
                r.reviewComment());
    }

    private static AdminView adminView(Row r) {
        return new AdminView(r.userId(), r.username(), r.displayName(), r.role(), r.status(), r.skills(),
                labels(r.skills()), r.intro(), r.appliedAt(), r.reviewedAt(), r.reviewerName(), r.reviewComment());
    }
}
