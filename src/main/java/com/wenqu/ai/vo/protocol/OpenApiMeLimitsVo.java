package com.wenqu.ai.vo.protocol;

import io.swagger.v3.oas.annotations.media.Schema;

/** /v1/me 限流配置视图。 */
@Schema(description = "/v1/me 限流配置视图。")
public record OpenApiMeLimitsVo(
        @Schema(description = "是否启用")
        boolean enabled,
        @Schema(description = "限流窗口（秒）")
        int windowSeconds,
        @Schema(description = "聊天每分钟上限")
        int chatPerMinute,
        @Schema(description = "向量每分钟上限")
        int embeddingPerMinute,
        @Schema(description = "说明")
        String note
) {
}
