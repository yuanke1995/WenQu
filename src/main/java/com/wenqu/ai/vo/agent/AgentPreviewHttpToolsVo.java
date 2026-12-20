package com.wenqu.ai.vo.agent;

import java.util.List;

/** HTTP 工具集导入预览结果。 */
public record AgentPreviewHttpToolsVo(
        String suggestedName,
        String suggestedBaseUrl,
        List<String> warnings,
        List<AgentPreviewOpVo> ops) {
}
