package com.wenqu.ai.vo.auth;

import io.swagger.v3.oas.annotations.media.Schema;

/** OIDC 授权地址。 */
@Schema(description = "OIDC 授权地址（前端整页跳转）")
public record OidcLoginUrlVo(
        @Schema(description = "IdP 授权地址（含一次性 state）") String loginUrl) {
}
