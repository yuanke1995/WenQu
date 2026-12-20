package com.wenqu.ai.vo.mcp;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 试调用结果。
 * <p>成功给 {@code resultText}，失败给 {@code error}，故按非空下发。
 */
@Schema(description = "MCP 工具试调用结果")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record McpInvokeVo(
        @Schema(description = "调用是否成功（业务失败也是 false，不是 5xx）") boolean ok,
        @Schema(description = "工具输出正文（成功时返回，超 50KB 已截断）") String resultText,
        @Schema(description = "失败原因（失败时返回）") String error,
        @Schema(description = "耗时（毫秒）") long durationMs) {
}
