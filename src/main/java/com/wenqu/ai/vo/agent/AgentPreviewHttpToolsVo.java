package com.wenqu.ai.vo.agent;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** HTTP 工具集导入预览结果。 */
@Schema(description = "HTTP 工具集导入预览结果")
public record AgentPreviewHttpToolsVo(
        @Schema(description = "建议的工具集名称（取 OpenAPI info.title）")
        String suggestedName,
        @Schema(description = "建议的网关地址（取 servers[0].url，无则为空串）")
        String suggestedBaseUrl,
        @Schema(description = "解析告警（逐条说明被跳过或降级的内容）")
        List<String> warnings,
        @Schema(description = "解析出的操作清单")
        List<AgentPreviewOpVo> ops) {
}
