package com.wenqu.ai.vo.chat;

import io.swagger.v3.oas.annotations.media.Schema;

/** 插话即时送达的结果。 */
@Schema(description = "插话即时送达的结果")
public record SteerAcceptedVo(
        @Schema(description = "是否已送进正在跑的一轮（false=这一轮已收尾，可改走排队）") boolean accepted,
        @Schema(description = "送达后产生的消息 ID（未送达为空串）") String messageId) {
}
