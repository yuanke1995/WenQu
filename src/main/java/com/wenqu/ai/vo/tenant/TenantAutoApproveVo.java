package com.wenqu.ai.vo.tenant;

import io.swagger.v3.oas.annotations.media.Schema;

/** 自动开通设置。 */
@Schema(description = "自动开通设置（域名白名单）")
public record TenantAutoApproveVo(
        @Schema(description = "是否开启自动开通")
        boolean enabled,
        @Schema(description = "命中的域名白名单（逗号分隔，已转小写）")
        String domains) {
}
