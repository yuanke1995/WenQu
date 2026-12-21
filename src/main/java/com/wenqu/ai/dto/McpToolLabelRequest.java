package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** MCP 工具中文名设置请求。 */
@Data
@Schema(description = "MCP 工具中文名请求")
public class McpToolLabelRequest {
    @Schema(description = "工具名")
    private Object tool;
    @Schema(description = "中文名（空=恢复默认）")
    private Object label;
}
