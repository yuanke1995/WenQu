package com.wenqu.ai.vo.chat;

import io.swagger.v3.oas.annotations.media.Schema;

/** 停止本轮的结果。 */
@Schema(description = "停止本轮的结果")
public record ChatStopTurnVo(
        @Schema(description = "是否真的停到了在跑的一轮（false=没有在跑的回答）") boolean stopped) {
}
