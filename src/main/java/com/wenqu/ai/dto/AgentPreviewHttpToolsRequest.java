package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** HTTP 工具集导入预览请求：spec 为 OpenAPI 3.x JSON/YAML 文本。 */
@Data
@Schema(description = "HTTP 工具集导入预览请求")
public class AgentPreviewHttpToolsRequest {
    @Schema(description = "OpenAPI 3.x 文档的 JSON 或 YAML 文本")
    private Object spec;
}
