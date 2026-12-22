package com.wenqu.ai.vo.team;

import io.swagger.v3.oas.annotations.media.Schema;

/** 团队动态条目：成员消息或任务事件，按时间倒序混排。 */
@Schema(description = "团队动态条目（成员消息或任务事件）")
public record TeamFeedItemVo(
        @Schema(description = "条目类型：message=成员消息 / task=任务事件") String kind,
        @Schema(description = "发生时刻（yyyy-MM-dd HH:mm:ss；消息取不到时为空串）") String at,
        @Schema(description = "发送方（kind=message；lead 表示主成员）") String from,
        @Schema(description = "接收方（kind=message）") String to,
        @Schema(description = "消息正文（kind=message，截断 300 字）") String text,
        @Schema(description = "任务 ID（kind=task）") String taskId,
        @Schema(description = "任务标题（kind=task）") String subject,
        @Schema(description = "任务事件类型（kind=task）") String ekind,
        @Schema(description = "任务事件摘要（kind=task）") String detail) {
}
