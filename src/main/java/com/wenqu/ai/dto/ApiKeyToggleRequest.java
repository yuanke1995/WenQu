package com.wenqu.ai.dto;
import lombok.Data;
/** API Key 启停/授权 MCP 入口请求。 */
@Data
public class ApiKeyToggleRequest {
    private Object disabled;
    private Object mcpEnabled;
}
