package com.wenqu.ai.dto;

import lombok.Data;

/** HTTP 工具集导入预览请求：spec 为 OpenAPI 3.x JSON/YAML 文本。 */
@Data
public class AgentPreviewHttpToolsRequest {
    private Object spec;
}
