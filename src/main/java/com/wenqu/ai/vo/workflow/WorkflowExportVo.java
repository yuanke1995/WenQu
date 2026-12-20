package com.wenqu.ai.vo.workflow;

/** 工作流导出内容（备份 / 跨环境迁移 / 市场上架共用一份格式）。 */
public record WorkflowExportVo(String name, String description, String dsl) {
}
