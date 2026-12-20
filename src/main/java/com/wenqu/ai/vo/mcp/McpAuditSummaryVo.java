package com.wenqu.ai.vo.mcp;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

/**
 * 调用审计汇总。
 * <p>{@code byTool} 的分组列由 SQL 决定（toolName/channel/cnt/failCnt/avgMs），保持动态行。
 */
@Schema(description = "MCP 调用审计汇总")
public record McpAuditSummaryVo(
        @Schema(description = "调用总数") long total,
        @Schema(description = "成功数") long success,
        @Schema(description = "失败数") long failed,
        @Schema(description = "按工具×通道聚合（最多 20 行）") List<Map<String, Object>> byTool) {
}
