package com.wenqu.ai.vo.rbac;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 用户的有效授权点视图。 */
@Schema(description = "用户的有效授权点视图")
public record RoleEffectiveVo(
        @Schema(description = "成员 uid") String uid,
        @Schema(description = "该成员的全部角色码") List<String> roles,
        @Schema(description = "有效授权点（管理员级为 [(admin:all-allow)]）") List<String> permissions,
        @Schema(description = "全局 deny 清单（管理员级也显形）") List<String> globalDenies) {
}
