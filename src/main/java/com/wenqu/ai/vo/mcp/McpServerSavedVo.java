package com.wenqu.ai.vo.mcp;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 新增 / 编辑 / 启停 / 删除的回包。
 * <p>新增与编辑回 {@code id/name}，启停回 {@code id/enabled}，删除只回 {@code id}，故按非空下发。
 */
@Schema(description = "MCP 服务写操作回包")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record McpServerSavedVo(
        @Schema(description = "服务 ID") String id,
        @Schema(description = "服务名（删除/启停时不返回）") String name,
        @Schema(description = "操作后的启用状态（仅启停返回）") Boolean enabled) {
}
