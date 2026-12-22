package com.wenqu.ai.vo.mcp;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** MCP 面板状态（工具总闸 + 服务清单）。 */
@Schema(description = "MCP 面板状态")
public record McpStatusVo(
        @Schema(description = "工具总闸是否开启") boolean toolsEnabled,
        @Schema(description = "可见的 MCP 服务") List<McpServerRowVo> servers) {
}
