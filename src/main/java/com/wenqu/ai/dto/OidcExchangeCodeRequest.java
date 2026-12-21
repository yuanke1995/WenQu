package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** OIDC/SAML 一次性 code 兑换登录结果请求。 */
@Schema(description = "OIDC 授权码换令牌请求")
@Data
public class OidcExchangeCodeRequest  {
    @Schema(description = "OIDC 回调带回的授权码")
    private String code;
}
