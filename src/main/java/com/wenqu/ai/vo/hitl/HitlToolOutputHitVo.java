package com.wenqu.ai.vo.hitl;

import io.swagger.v3.oas.annotations.media.Schema;

/** 外溢原文的一处检索命中。 */
@Schema(description = "外溢原文的一处检索命中")
public record HitlToolOutputHitVo(
        @Schema(description = "命中行号（1 起）") long line,
        @Schema(description = "命中处的字符偏移（用于跳到那一段）") int offset,
        @Schema(description = "命中行文本（超长已截断并加省略号）") String text) {
}
