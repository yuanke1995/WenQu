package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** MCP 调用审计查询参数（GET /mcp/audit-logs 的 query 参数对象：Spring 按名字绑定，HTTP 契约不变）。 */
@Data
@Schema(description = "MCP 调用审计查询参数")
public class McpAuditQuery {
    @Schema(description = "渠道")
    private String channel;
    @Schema(description = "工具名")
    private String tool;
    @Schema(description = "成功与否（1/0）")
    private Integer success;
    @Schema(description = "页码（默认 1）")
    private Integer page = 1;
    @Schema(description = "每页条数（默认 20）")
    private Integer size = 20;
}
