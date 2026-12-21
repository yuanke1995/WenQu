package com.wenqu.ai.vo.provider;

import io.swagger.v3.oas.annotations.media.Schema;

/** 供应商近 7 天调用量。 */
@Schema(description = "供应商近 7 天调用量")
public record ProviderUsageVo(
        @Schema(description = "近 7 天调用次数")
        long calls) {
}
