package com.wenqu.ai.vo.mcp;

import io.swagger.v3.oas.annotations.media.Schema;

/** 导入被跳过的一条。 */
@Schema(description = "导入被跳过的 MCP 服务")
public record McpSkippedItemVo(
        @Schema(description = "服务名（缺名时为空串）") String name,
        @Schema(description = "跳过原因") String reason) {
}
