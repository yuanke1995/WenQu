package com.wenqu.ai.vo.chat;

import io.swagger.v3.oas.annotations.media.Schema;

/** 消息分组（多版本回答/按轮删除）的变更结果。 */
@Schema(description = "消息分组的变更结果")
public record MessageGroupMutationVo(
        @Schema(description = "受影响的消息条数（切换版本=恢复的条数，撤销删除=恢复的条数）") int restored) {
}
