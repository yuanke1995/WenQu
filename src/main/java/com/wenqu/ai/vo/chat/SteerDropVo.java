package com.wenqu.ai.vo.chat;

import io.swagger.v3.oas.annotations.media.Schema;

/** 丢弃排队插话的结果。 */
@Schema(description = "丢弃排队插话的结果")
public record SteerDropVo(
        @Schema(description = "是否已丢弃（false=条目不存在或已送出，不能假装撤回）") boolean ok) {
}
