package com.wenqu.ai.vo.mcp;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** MCP 服务一览行。 */
@Schema(description = "MCP 服务一览行")
public record McpServerRowVo(
        @Schema(description = "服务 ID") String id,
        @Schema(description = "服务名（同一用户内唯一）") String name,
        @Schema(description = "归属：personal=个人 / platform=平台级") String scope,
        @Schema(description = "引用串：个人行 {uid}/{name}，平台行为裸名") String ref,
        @Schema(description = "服务地址") String url,
        @Schema(description = "传输类型：streamable / sse") String type,
        @Schema(description = "是否配置了凭据（只给有无，值永不出服务端）") boolean hasHeaders,
        @Schema(description = "凭据键名（值永不出服务端）") List<String> headerKeys,
        @Schema(description = "是否启用") boolean enabled,
        @Schema(description = "连接状态：connected / failed:原因 / disabled / unknown") String state,
        @Schema(description = "是否已连接") boolean connected,
        @Schema(description = "工具清单（本次取到的；未取到为空表）") List<McpToolVo> tools,
        @Schema(description = "工具数") int toolCount) {
}
