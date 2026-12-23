package com.wenqu.ai.vo.team;

import io.swagger.v3.oas.annotations.media.Schema;

/** 团队收件箱队列项（UI 队列投影）。 */
@Schema(description = "团队收件箱队列项")
public record TeamInboxItemVo(
        @Schema(description = "收件箱项 ID") String id,
        @Schema(description = "目标成员会话 ID；lead 为根会话 ID") String memberSessionId,
        @Schema(description = "目标成员名；lead 表示主助手") String memberName,
        @Schema(description = "类型：SPAWN/ASSIGN/MESSAGE/BROADCAST/TASK_SETTLED/PANEL") String kind,
        @Schema(description = "发送方") String sender,
        @Schema(description = "正文摘要（最长 240 字）") String textPreview,
        @Schema(description = "状态：QUEUED/APPLIED/DROPPED/FAILED") String status,
        @Schema(description = "创建时间（epoch 毫秒）") long createdAt,
        @Schema(description = "被模型读取时间（epoch 毫秒；未读为 0）") long appliedAt,
        @Schema(description = "消费它的那一轮 turnId；未消费为空串") String turnId,
        @Schema(description = "尝试次数") int attempts,
        @Schema(description = "最近失败原因；无则为空串") String lastError) {
}
