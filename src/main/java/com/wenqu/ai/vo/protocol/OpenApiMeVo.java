package com.wenqu.ai.vo.protocol;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** GET /api/ai/v1/me 自检响应。 */
@Schema(description = "GET /api/ai/v1/me 自检响应。")
public record OpenApiMeVo(
        @Schema(description = "Key 名称")
        String key,
        @Schema(description = "Key 前缀")
        String keyPrefix,
        @Schema(description = "能力范围")
        List<String> scopes,
        @Schema(description = "代表身份")
        String actAs,
        @Schema(description = "身份绑定方式")
        String actAsBinding,
        @Schema(description = "身份说明")
        String actAsNote,
        @Schema(description = "过期时间")
        String expiresAt,
        @Schema(description = "限流配置")
        OpenApiMeLimitsVo limits,
        @Schema(description = "近 30 天用量")
        OpenApiMeUsageVo usage30d,
        @Schema(description = "契约地址")
        String contract,
        @Schema(description = "各配额维度的上限、已用、剩余、重置时间与来源")
        List<OpenApiMeQuotaVo> quotas
) {
}
