package com.wenqu.ai.vo.market;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.Map;

/** 市场页签计数与 MCP 配额。 */
@Schema(description = "市场页签计数与 MCP 配额")
public record MarketCountsVo(
        @Schema(description = "各类型条目数（键：skill/agent/workflow/mcp）") Map<String, Long> byType,
        @Schema(description = "我上架的条数（跨类型）") long mine,
        @Schema(description = "我已安装的条数") long installed,
        @Schema(description = "可更新的条数（MCP 与已下架不参与）") long updates,
        @Schema(description = "MCP 服务配额用量") MarketMcpQuotaVo mcpQuota) {
}
