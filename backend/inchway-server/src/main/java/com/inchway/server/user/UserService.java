package com.inchway.server.user;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.common.api.PageResult;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/** 用户的查询与创建。密码只存 BCrypt 哈希。 */
@Service
public class UserService {

    private final UserMapper users;
    private final Clock clock;
    private final PasswordEncoder passwordEncoder;

    public UserService(UserMapper users, Clock clock, PasswordEncoder passwordEncoder) {
        this.users = users;
        this.clock = clock;
        this.passwordEncoder = passwordEncoder;
    }

    public Optional<UserEntity> findByUsername(String username) {
        return Optional.ofNullable(users.selectOne(
                Wrappers.<UserEntity>lambdaQuery().eq(UserEntity::getUsername, username)));
    }

    public UserEntity get(long id) {
        UserEntity u = users.selectById(id);
        if (u == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "用户不存在");
        }
        return u;
    }

    public UserEntity create(String username, String rawPassword, String displayName, Role role, Long orgId) {
        UserEntity u = new UserEntity();
        u.setUsername(username);
        u.setPasswordHash(rawPassword == null ? null : passwordEncoder.encode(rawPassword));
        u.setDisplayName(displayName);
        u.setRole(role.name());
        u.setOrgId(orgId);
        u.setStatus("ACTIVE");
        u.setCreatedAt(OffsetDateTime.now(clock));
        users.insert(u);
        return u;
    }

    public void markLogin(long id) {
        UserEntity u = new UserEntity();
        u.setId(id);
        u.setLastLoginAt(OffsetDateTime.now(clock));
        users.updateById(u);
    }

    /** 改角色；处置单位要带所属组织，其他角色清空组织。 */
    public void updateRole(long id, Role role, Long orgId) {
        users.update(null, Wrappers.<UserEntity>lambdaUpdate()
                .set(UserEntity::getRole, role.name())
                .set(UserEntity::getOrgId, role == Role.ORG_HANDLER ? orgId : null)
                .eq(UserEntity::getId, id));
    }

    /** 启用或停用账号（ACTIVE / DISABLED）。 */
    public void setStatus(long id, String status) {
        users.update(null, Wrappers.<UserEntity>lambdaUpdate().set(UserEntity::getStatus, status).eq(UserEntity::getId, id));
    }

    /** 分页列出用户（page 从 1 开始）。 */
    public PageResult<UserView> page(int page, int size) {
        if (page < 1 || size < 1 || size > 100) {
            throw new BizException(ErrorCode.PARAM_INVALID, "page 从 1 开始，size 取 1–100");
        }
        long total = users.selectCount(null);
        long offset = (long) (page - 1) * size;
        List<UserView> records = users.selectList(Wrappers.<UserEntity>lambdaQuery()
                        .orderByAsc(UserEntity::getId)
                        .last("LIMIT " + size + " OFFSET " + offset))
                .stream().map(UserView::of).toList();
        return new PageResult<>(records, total);
    }
}
