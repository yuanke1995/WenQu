package com.wenqu.ai.vo.auth;

import io.swagger.v3.oas.annotations.media.Schema;

/** 登录页可见的单个认证源。 */
@Schema(description = "登录页可见的认证源")
public record PublicProviderVo(
        @Schema(description = "认证源 ID") String id,
        @Schema(description = "认证源显示名") String name) {
}
