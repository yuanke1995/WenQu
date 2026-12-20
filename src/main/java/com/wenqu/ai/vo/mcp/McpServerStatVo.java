package com.wenqu.ai.vo.mcp;

import io.swagger.v3.oas.annotations.media.Schema;

/** 按服务聚合的调用统计。 */
@Schema(description = "按服务聚合的 MCP 调用统计")
public record McpServerStatVo(
        @Schema(description = "服务名") String server,
        @Schema(description = "调用次数") long calls,
        @Schema(description = "失败次数") long failed,
        @Schema(description = "平均耗时（毫秒）") long avgMs) {
}
