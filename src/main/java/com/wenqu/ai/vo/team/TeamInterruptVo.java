package com.wenqu.ai.vo.team;

import io.swagger.v3.oas.annotations.media.Schema;

/** 中断成员的结果。 */
@Schema(description = "中断成员当前工作的结果")
public record TeamInterruptVo(
        @Schema(description = "是否已发出中断（false=该成员没有在跑的工作）") boolean interrupted) {
}
