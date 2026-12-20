package com.wenqu.ai.vo.mcp;

import io.swagger.v3.oas.annotations.media.Schema;

/** 设置工具中文名的结果。 */
@Schema(description = "设置 MCP 工具中文名的结果")
public record McpToolLabelVo(
        @Schema(description = "服务 ID") String id,
        @Schema(description = "工具裸名") String tool,
        @Schema(description = "生效的中文名（清空后回落裸名）") String label) {
}
