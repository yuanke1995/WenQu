package com.wenqu.ai.vo.protocol;

import java.util.List;
import java.util.Map;
import io.swagger.v3.oas.annotations.media.Schema;

/** GET /api/ai/v1/openapi.json 响应（components 为动态 schema 映射，保持原结构）。 */
@Schema(description = "GET /api/ai/v1/openapi.json 响应（components 为动态 schema 映射，保持原结构）。")
public record OpenApiSpecVo(
        @Schema(description = "OpenAPI 版本")
        String openapi,
        @Schema(description = "文档信息")
        OpenApiInfoVo info,
        @Schema(description = "服务地址列表")
        List<OpenApiServerVo> servers,
        @Schema(description = "鉴权方案")
        List<Map<String, List<String>>> security,
        @Schema(description = "路径清单")
        Map<String, Map<String, OpenApiOperationVo>> paths,
        @Schema(description = "组件 schema")
        Map<String, Object> components
) {
}
