package com.wenqu.ai.vo.team;

import io.swagger.v3.oas.annotations.media.Schema;

/** 向成员发消息的结果。 */
@Schema(description = "向成员发消息的结果")
public record TeamSendVo(
        @Schema(description = "消息是否已投递到成员邮箱") boolean delivered) {
}
