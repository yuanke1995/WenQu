package com.wenqu.ai.vo.rbac;

import io.swagger.v3.oas.annotations.media.Schema;

/** 挂着某角色的成员。 */
@Schema(description = "挂着某角色的成员")
public record RoleMemberVo(
        @Schema(description = "成员 uid") String uid,
        @Schema(description = "授予来源：manual / idp / service") String grantedBy,
        @Schema(description = "成员昵称（用户已删但角色行残留时为 null）") String username,
        @Schema(description = "成员状态：1=启用 0=禁用（用户已删为 null）") Integer status) {
}
