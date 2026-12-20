package com.wenqu.ai.vo.apikey;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 启停 / MCP 开关的结果。
 * <p>两个开关互斥：启停回 {@code disabled}，MCP 回 {@code mcpEnabled}，故按非空下发。
 */
@Schema(description = "API Key 开关结果")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiKeyToggleVo(
        @Schema(description = "Key ID") String id,
        @Schema(description = "停用状态（仅启停端点返回）") Boolean disabled,
        @Schema(description = "是否允许作为 MCP 凭据（仅 MCP 开关端点返回）") Boolean mcpEnabled) {
}
