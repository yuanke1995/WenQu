package com.wenqu.ai.vo.rbac;

import io.swagger.v3.oas.annotations.media.Schema;

/** 权限域概览的汇总数字。 */
@Schema(description = "权限域概览的汇总数字")
public record RoleOverviewSummaryVo(
        @Schema(description = "角色总数") long roles,
        @Schema(description = "启用中的角色数") long activeRoles,
        @Schema(description = "管理员级角色数") long adminRoles,
        @Schema(description = "无成员的自定义角色数") long rolesWithoutMembers,
        @Schema(description = "菜单总数") long menus,
        @Schema(description = "隐藏菜单数") long hiddenMenus,
        @Schema(description = "接口总数") long apis,
        @Schema(description = "未标注授权点的接口数") long apisWithoutPermission,
        @Schema(description = "未挂菜单的接口数") long apisWithoutMenu,
        @Schema(description = "授权点总数") long permissions,
        @Schema(description = "7 天内到期的授权数") long expiringGrants) {
}
