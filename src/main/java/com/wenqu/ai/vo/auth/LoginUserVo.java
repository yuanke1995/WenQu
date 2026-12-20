package com.wenqu.ai.vo.auth;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 登录返回里的用户画像。 */
@Schema(description = "登录返回的用户画像")
public record LoginUserVo(
        @Schema(description = "登录账号（uid）") String uid,
        @Schema(description = "昵称") String username,
        @Schema(description = "主角色码") String role,
        @Schema(description = "全部角色码") List<String> roles,
        @Schema(description = "所属部门 ID（未分配为 null）") String departmentId,
        @Schema(description = "是否管理员级") boolean admin,
        @Schema(description = "首个绑定的认证源 ID（未绑定为 null）") String oidcProvider,
        @Schema(description = "首个绑定的外部标识（未绑定为 null）") String oidcSub) {
}
