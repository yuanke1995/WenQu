package com.wenqu.ai.vo.mcp;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 个人 MCP 调用统计。 */
@Schema(description = "个人 MCP 调用统计")
public record McpSelfStatsVo(
        @Schema(description = "调用总数") long total,
        @Schema(description = "成功数") long success,
        @Schema(description = "失败数") long failed,
        @Schema(description = "平均耗时（毫秒）") long avgMs,
        @Schema(description = "按服务聚合") List<McpServerStatVo> byServer,
        @Schema(description = "按工具聚合（调用数降序，最多 20）") List<McpToolStatVo> byTool) {
}
