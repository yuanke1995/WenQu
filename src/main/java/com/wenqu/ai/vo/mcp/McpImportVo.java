package com.wenqu.ai.vo.mcp;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 批量导入 MCP 服务的结果。 */
@Schema(description = "批量导入 MCP 服务的结果")
public record McpImportVo(
        @Schema(description = "导入成功的服务") List<McpImportedItemVo> added,
        @Schema(description = "被跳过的条目与原因") List<McpSkippedItemVo> skipped) {
}
