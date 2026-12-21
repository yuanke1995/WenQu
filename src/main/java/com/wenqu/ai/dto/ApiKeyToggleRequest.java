package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** API Key 启停/授权 MCP 入口请求。 */
@Data
@Schema(description = "API Key 启停/MCP 开关请求")
public class ApiKeyToggleRequest {
    @Schema(description = "是否停用：true=停用 false=启用")
    private Object disabled;
    @Schema(description = "是否允许该 Key 访问 MCP 端点")
    private Object mcpEnabled;
}
