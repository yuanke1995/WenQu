package com.wenqu.ai.dto;
import lombok.Data;
/** 新增 MCP 服务请求。 */
@Data
public class McpServerAddRequest {
    private Object name;
    private Object url;
    private Object type;
    private Object enabled;
    private Object headers;
}
