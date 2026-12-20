package com.wenqu.ai.vo.agent;

import java.util.Map;

/** HTTP 工具集导入预览里的单个操作。 */
public record AgentPreviewOpVo(
        String operationId,
        String method,
        String path,
        String summary,
        boolean hasBody,
        Object params,
        Map<String, Object> inputSchema) {
}
