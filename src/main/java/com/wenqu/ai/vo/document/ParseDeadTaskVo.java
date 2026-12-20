package com.wenqu.ai.vo.document;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** 作废（终态失败）解析任务行。 */
@Schema(description = "作废解析任务行（重试耗尽后只能清理）")
public record ParseDeadTaskVo(
        @Schema(description = "解析任务 ID") String taskId,
        @Schema(description = "关联文档 ID") String docId,
        @Schema(description = "任务归属知识库 ID") String kbId,
        @Schema(description = "已尝试次数") Integer attempt,
        @Schema(description = "最大尝试次数") Integer maxAttempt,
        @Schema(description = "最后一次失败原因") String error,
        @Schema(description = "任务结束时刻") LocalDateTime finishTime,
        @Schema(description = "文档文件名（文档已删则为空，即孤儿任务）") String fileName) {
}
