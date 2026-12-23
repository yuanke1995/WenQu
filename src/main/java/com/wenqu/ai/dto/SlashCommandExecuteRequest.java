package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** 执行一条斜杠命令的请求体。 */
@Schema(description = "斜杠命令执行请求")
public record SlashCommandExecuteRequest(
        @Schema(description = "当前会话 ID（requiresSession 命令必填）") String sessionId,
        @Schema(description = "完整命令行，如 /team on") String line) {
}
