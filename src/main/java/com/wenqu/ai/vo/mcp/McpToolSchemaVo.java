package com.wenqu.ai.vo.mcp;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.Map;

/**
 * 单个工具的入参 schema（管理页「试调用」右侧参数说明）。
 * <p>{@code inputSchema} 是任意 JSON Schema，按原样透出。
 */
@Schema(description = "MCP 工具的入参 schema")
public record McpToolSchemaVo(
        @Schema(description = "工具裸名") String name,
        @Schema(description = "生效的中文名") String label,
        @Schema(description = "工具描述（未提供为空串）") String description,
        @Schema(description = "JSON Schema（type/properties/required/$defs 等，原样透出）") Map<String, Object> inputSchema) {
}
