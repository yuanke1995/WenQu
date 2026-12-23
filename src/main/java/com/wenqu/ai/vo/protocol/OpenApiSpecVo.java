package com.wenqu.ai.vo.protocol;

import java.util.List;
import java.util.Map;

/** GET /api/ai/v1/openapi.json 响应（components 为动态 schema 映射，保持原结构）。 */
public record OpenApiSpecVo(
        String openapi,
        OpenApiInfoVo info,
        List<OpenApiServerVo> servers,
        List<Map<String, List<String>>> security,
        Map<String, Map<String, OpenApiOperationVo>> paths,
        Map<String, Object> components) {
}
