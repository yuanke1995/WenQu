package com.wenqu.ai.vo.auth;

import io.swagger.v3.oas.annotations.media.Schema;

/** 单点登录一次性 code 的兑换结果（令牌 + 用户 + 登录后跳转路径）。 */
@Schema(description = "单点登录 code 兑换结果")
public record SsoExchangeVo(
        @Schema(description = "访问令牌（Bearer）") String token,
        @Schema(description = "登录用户画像") LoginUserVo user,
        @Schema(description = "登录成功后前端要去的路径") String redirectPath) {
}
