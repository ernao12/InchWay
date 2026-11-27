package com.inchway.server.config;

import cn.dev33.satoken.interceptor.SaInterceptor;
import cn.dev33.satoken.router.SaRouter;
import cn.dev33.satoken.stp.StpUtil;
import com.inchway.server.user.Role;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 路由鉴权：/api/v1/** 默认要登录，少数公开接口除外；/api/v1/admin/** 只允许管理端角色。
 * 令牌放在请求头 {@code Authorization: Bearer <token>}（application.yml 的 sa-token 配置）。
 */
@Configuration(proxyBeanMethods = false)
public class SaTokenConfig implements WebMvcConfigurer {

    /** 不登录也能访问的接口。 */
    static final String[] PUBLIC_APIS = {"/api/v1/auth/login", "/api/v1/obstacle-types"};

    private static final String[] ADMIN_ROLES = Role.ADMIN_ROLES.toArray(String[]::new);

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new SaInterceptor(handler -> {
            SaRouter.match("/api/v1/**").notMatch(PUBLIC_APIS).check(r -> StpUtil.checkLogin());
            SaRouter.match("/api/v1/admin/**", r -> StpUtil.checkRoleOr(ADMIN_ROLES));
        })).addPathPatterns("/api/v1/**");
    }
}
