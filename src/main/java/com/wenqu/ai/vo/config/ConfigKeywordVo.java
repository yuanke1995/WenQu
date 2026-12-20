package com.wenqu.ai.vo.config;

import io.swagger.v3.oas.annotations.media.Schema;

/** 关键词引擎可用性。 */
@Schema(description = "关键词引擎可用性")
public record ConfigKeywordVo(
        @Schema(description = "关键词引擎（Meilisearch）当前是否可用") boolean available) {
}
