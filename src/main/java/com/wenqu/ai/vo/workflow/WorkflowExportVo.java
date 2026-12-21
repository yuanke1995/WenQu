package com.wenqu.ai.vo.workflow;

import io.swagger.v3.oas.annotations.media.Schema;

/** 工作流导出内容（备份 / 跨环境迁移 / 市场上架共用一份格式）。 */
@Schema(description = "工作流导出内容（备份 / 跨环境迁移 / 市场上架共用一份格式）")
public record WorkflowExportVo(
        @Schema(description = "工作流名称")
        String name,
        @Schema(description = "描述（无则空串）")
        String description,
        @Schema(description = "工作流定义 JSON 全文（画布可直接加载）")
        String dsl) {
}
