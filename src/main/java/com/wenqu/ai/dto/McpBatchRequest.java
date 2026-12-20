package com.wenqu.ai.dto;
import lombok.Data;
/** MCP 批量删除/启停请求。 */
@Data
public class McpBatchRequest {
    private Object ids;
    private Object enabled;
}
