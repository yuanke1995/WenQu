package com.wenqu.ai.vo.mcp;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 调用审计分页。
 * <p>行结构为 {@code c_ai_mcp_call_log} 实体全字段。
 */
@Schema(description = "MCP 调用审计分页")
public record McpAuditPageVo(
        @Schema(description = "总条数") long total,
        @Schema(description = "当前页码（1 起）") int page,
        @Schema(description = "每页条数") int size,
        @Schema(description = "本页调用记录（实体全字段）") List<Object> rows) {
}
