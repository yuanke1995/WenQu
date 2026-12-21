package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** MCP 工具试调用请求。 */
@Schema(description = "调用 MCP 工具请求")
@Data
public class McpInvokeRequest  {
    @Schema(description = "工具入参（JSON 对象）")
    private Object args;
}
