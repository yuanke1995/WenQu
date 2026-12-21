package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** MCP 服务启停请求。 */
@Schema(description = "MCP 服务启停请求")
@Data
public class McpEnabledRequest  {
    @Schema(description = "是否启用：true=启用 false=停用")
    private Object enabled;
}
