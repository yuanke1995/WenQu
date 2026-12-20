package com.wenqu.ai.vo.mcp;

import io.swagger.v3.oas.annotations.media.Schema;

/** 导入成功的一条。 */
@Schema(description = "导入成功的 MCP 服务")
public record McpImportedItemVo(
        @Schema(description = "服务 ID") String id,
        @Schema(description = "服务名") String name) {
}
