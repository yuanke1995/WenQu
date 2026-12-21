package com.wenqu.ai.vo.workflow;

import io.swagger.v3.oas.annotations.media.Schema;

/** 内置工作流模板。 */
@Schema(description = "内置工作流模板")
public record WorkflowTemplateVo(
        @Schema(description = "模板稳定标识（前端选用）")
        String key,
        @Schema(description = "模板名称")
        String name,
        @Schema(description = "模板说明")
        String description,
        @Schema(description = "节点数")
        int nodeCount,
        @Schema(description = "工作流定义 JSON 全文（可直接作为新建接口的 dsl 入参）")
        String dsl) {
}
