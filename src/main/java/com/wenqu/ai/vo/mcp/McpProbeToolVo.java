package com.wenqu.ai.vo.mcp;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 探测结果里的工具行。
 * <p>与 {@link McpToolVo} 的差别：探测只回名字与描述（尚未建立连接，没有手工中文名可取）。
 */
@Schema(description = "探测结果里的工具行")
public record McpProbeToolVo(
        @Schema(description = "工具裸名") String name,
        @Schema(description = "工具描述（已截断）") String description) {
}
