package com.wenqu.ai.vo.session;

import io.swagger.v3.oas.annotations.media.Schema;

/** 归档会话计数。 */
@Schema(description = "归档会话计数")
public record SessionArchiveCountVo(
        @Schema(description = "本人名下归档会话总数") long count) {
}
