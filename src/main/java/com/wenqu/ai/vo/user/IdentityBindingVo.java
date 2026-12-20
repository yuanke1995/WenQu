package com.wenqu.ai.vo.user;

import io.swagger.v3.oas.annotations.media.Schema;

/** 成员的外部身份绑定。 */
@Schema(description = "成员的外部身份绑定（认证源 + 外部标识）")
public record IdentityBindingVo(
        @Schema(description = "认证源 ID") String providerId,
        @Schema(description = "该认证源下的外部标识") String externalId) {
}
