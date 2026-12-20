package com.wenqu.ai.vo.team;

import io.swagger.v3.oas.annotations.media.Schema;

/** 团队任务节点。 */
@Schema(description = "团队任务节点（看板卡）")
public record TeamTaskVo(
        @Schema(description = "任务 ID") String id,
        @Schema(description = "任务标题") String subject,
        @Schema(description = "任务说明") String description,
        @Schema(description = "归一化状态：READY=可领取 / PENDING=等待前置 / 其余为框架终态大写") String state,
        @Schema(description = "领取该任务的成员名（无人领取为 null）") String ownerName,
        @Schema(description = "尚未完成的前置任务数") int blockedCount,
        @Schema(description = "任务结果（未完成时为 null）") String result) {
}
