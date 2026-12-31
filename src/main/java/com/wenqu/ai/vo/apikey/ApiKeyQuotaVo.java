package com.wenqu.ai.vo.apikey;

import java.util.List;
import com.wenqu.ai.vo.protocol.OpenApiMeQuotaVo;
import io.swagger.v3.oas.annotations.media.Schema;

/** 个人 API 密钥的配额与用量只读视图（登录态查看；与 /v1/me 的 quotas[] 同一口径）。 */
@Schema(description = "API 密钥配额与用量（只读）")
public record ApiKeyQuotaVo(
        @Schema(description = "Key ID")
        String keyId,
        @Schema(description = "用途名称")
        String name,
        @Schema(description = "明文前缀")
        String keyPrefix,
        @Schema(description = "请求限流总闸是否开启")
        boolean rateLimitEnabled,
        @Schema(description = "各配额维度的上限、已用、剩余、重置时间与来源（与 GET /api/ai/v1/me 的 quotas[] 同口径）")
        List<OpenApiMeQuotaVo> quotas
) {
}
