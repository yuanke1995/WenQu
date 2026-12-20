package com.wenqu.ai.vo.mcp;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 连通性探测结果。
 * <p>成功时给 {@code tools/toolCount}，失败时给 {@code error}，故按非空下发。
 */
@Schema(description = "MCP 连通性探测结果")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record McpProbeVo(
        @Schema(description = "是否连通可用") boolean available,
        @Schema(description = "探测到的工具（成功时返回）") List<McpProbeToolVo> tools,
        @Schema(description = "工具数（成功时返回）") Integer toolCount,
        @Schema(description = "失败原因（失败时返回）") String error) {
}
