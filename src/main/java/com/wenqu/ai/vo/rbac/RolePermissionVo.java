package com.wenqu.ai.vo.rbac;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

/** 某角色的权限绑定（菜单 + allow 授权点 + deny 规则）。 */
@Schema(description = "角色的权限绑定")
public record RolePermissionVo(
        @Schema(description = "绑定的菜单 ID") List<String> menuIds,
        @Schema(description = "允许的授权点编码") List<String> permissions,
        @Schema(description = "deny 规则（结构 {permissionCode,exempt}）") List<Map<String, Object>> denies) {
}
