package com.inchway.server.user;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * 角色（FR-W01）。一个用户只有一个角色，{@link #grantedRoles()} 给出它隐含拥有的全部角色，
 * 例如志愿者也能做公众能做的事（随手拍、确认“还在吗”）。
 */
public enum Role {
    /** 超级管理员：全部权限。 */
    SUPER_ADMIN,
    /** 运营：看板、配置、志愿者审核。 */
    OPERATOR,
    /** 审核员：AI 初筛后的人工复核。 */
    REVIEWER,
    /** 处置单位：接收和处理本单位辖区的工单。 */
    ORG_HANDLER,
    /** 志愿者（UniApp 志愿者模式）。 */
    VOLUNTEER,
    /** 公众（UniApp 随手拍）。 */
    PUBLIC,
    /** 求助用户：视障或行动障碍者（鸿蒙端）。 */
    ASSISTED;

    /** 管理端角色：能进 /api/v1/admin/**。 */
    public static final List<String> ADMIN_ROLES = List.of(
            SUPER_ADMIN.name(), OPERATOR.name(), REVIEWER.name(), ORG_HANDLER.name());

    public Set<Role> grantedRoles() {
        return switch (this) {
            case SUPER_ADMIN -> EnumSet.allOf(Role.class);
            case VOLUNTEER -> EnumSet.of(VOLUNTEER, PUBLIC);
            default -> EnumSet.of(this);
        };
    }
}
