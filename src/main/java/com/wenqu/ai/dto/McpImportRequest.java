package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** MCP 批量导入请求。 */
@Schema(description = "导入 MCP 服务清单请求")
@Data
public class McpImportRequest  {
    @Schema(description = "服务清单 [{name,url,type,headers}]")
    private Object servers;
}
