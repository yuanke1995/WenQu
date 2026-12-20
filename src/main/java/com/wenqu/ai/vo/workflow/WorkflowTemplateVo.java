package com.wenqu.ai.vo.workflow;

/** 内置工作流模板。 */
public record WorkflowTemplateVo(String key, String name, String description, int nodeCount, String dsl) {
}
