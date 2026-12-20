package com.wenqu.ai.vo.rbac;

import io.swagger.v3.oas.annotations.media.Schema;

/** 角色下拉选项（建档用，仅启用角色）。 */
@Schema(description = "角色下拉选项")
public record RoleOptionVo(
        @Schema(description = "角色编码") String code,
        @Schema(description = "角色名称") String name,
        @Schema(description = "是否管理员级") Integer adminFlag,
        @Schema(description = "是否内置") Integer builtin) {
}
