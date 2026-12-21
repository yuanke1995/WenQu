package com.wenqu.ai.vo.provider;

import io.swagger.v3.oas.annotations.media.Schema;

/** 连通性探测结果（先测后存）。 */
@Schema(description = "连通性探测结果（先测后存）")
public record ProviderProbeVo(
        @Schema(description = "是否连通可用")
        boolean available,
        @Schema(description = "探测耗时（毫秒）")
        long latencyMs,
        @Schema(description = "结论说明或失败原因")
        String detail) {
}
