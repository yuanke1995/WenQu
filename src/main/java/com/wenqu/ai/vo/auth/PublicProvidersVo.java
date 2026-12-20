package com.wenqu.ai.vo.auth;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 登录页可见的认证源清单（只给 id 与名称）。 */
@Schema(description = "登录页可见的认证源清单")
public record PublicProvidersVo(
        @Schema(description = "已配置且启用的认证源（OIDC 或 SAML）") List<PublicProviderVo> providers) {
}
