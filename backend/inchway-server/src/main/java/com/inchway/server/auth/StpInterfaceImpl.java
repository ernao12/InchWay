package com.inchway.server.auth;

import cn.dev33.satoken.stp.StpInterface;
import com.inchway.server.user.UserEntity;
import com.inchway.server.user.UserMapper;
import java.util.List;
import org.springframework.stereotype.Component;

/** 告诉 Sa-Token 每个登录用户有哪些角色（含隐含角色，见 Role#grantedRoles）。 */
@Component
public class StpInterfaceImpl implements StpInterface {

    private final UserMapper users;

    public StpInterfaceImpl(UserMapper users) {
        this.users = users;
    }

    @Override
    public List<String> getPermissionList(Object loginId, String loginType) {
        return List.of();
    }

    @Override
    public List<String> getRoleList(Object loginId, String loginType) {
        UserEntity u = users.selectById(Long.valueOf(String.valueOf(loginId)));
        if (u == null || !u.isActive()) {
            return List.of();
        }
        return u.roleEnum().grantedRoles().stream().map(Enum::name).toList();
    }
}
