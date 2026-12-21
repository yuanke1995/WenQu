package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** MCP 批量删除/启停请求。 */
@Data
@Schema(description = "MCP 服务批量操作请求")
public class McpBatchRequest {
    @Schema(description = "MCP 服务 ID 清单")
    private Object ids;
    @Schema(description = "批量启停：true=启用 false=停用")
    private Object enabled;
}
