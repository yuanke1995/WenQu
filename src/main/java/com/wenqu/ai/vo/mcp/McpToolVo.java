package com.wenqu.ai.vo.mcp;

import io.swagger.v3.oas.annotations.media.Schema;

/** MCP 服务提供的一个工具。 */
@Schema(description = "MCP 工具")
public record McpToolVo(
        @Schema(description = "工具裸名（MCP server 报的名字）") String name,
        @Schema(description = "手工中文名（未起名时为裸名）") String label,
        @Schema(description = "工具描述（已截断）") String description) {
}
