package com.wenqu.ai.vo.agent;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Map;

/** HTTP 工具集导入预览里的单个操作。 */
@Schema(description = "HTTP 工具集导入预览里的单个操作")
public record AgentPreviewOpVo(
        @Schema(description = "操作 ID（工具名来源）")
        String operationId,
        @Schema(description = "HTTP 方法")
        String method,
        @Schema(description = "接口路径")
        String path,
        @Schema(description = "摘要（作为工具说明的首句）")
        String summary,
        @Schema(description = "是否有请求体")
        boolean hasBody,
        @Schema(description = "路径/查询参数定义")
        Object params,
        @Schema(description = "由参数推导出的 JSON Schema（工具入参）")
        Map<String, Object> inputSchema) {
}
