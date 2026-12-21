package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 新增 MCP 服务请求。 */
@Data
@Schema(description = "添加 MCP 服务请求")
public class McpServerAddRequest {
    @Schema(description = "服务名称（工具名前缀来源）")
    private Object name;
    @Schema(description = "服务地址（Streamable HTTP 端点）")
    private Object url;
    @Schema(description = "传输类型（省略=streamable-http）")
    private Object type;
    @Schema(description = "是否启用")
    private Object enabled;
    @Schema(description = "附加请求头（如鉴权头；值加密入库）")
    private Object headers;
}
