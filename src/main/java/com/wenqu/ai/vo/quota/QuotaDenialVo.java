package com.wenqu.ai.vo.quota;

import io.swagger.v3.oas.annotations.media.Schema;

/** 429 拒绝明细行（按日 / Key / 端点 / 原因聚合）。 */
@Schema(description = "429 拒绝明细行")
public record QuotaDenialVo(
        @Schema(description = "日期（yyyy-MM-dd）")
        String day,
        @Schema(description = "API Key ID（空=非 Key 来源或系统调用）")
        String apiKeyId,
        @Schema(description = "API Key 名称（已删除/未知回落 ID）")
        String apiKeyName,
        @Schema(description = "端点（契约模板或实际路径）")
        String endpoint,
        @Schema(description = "归因原因（rate_limited:<dimension> 等）")
        String reason,
        @Schema(description = "次数")
        long calls
) {
}
