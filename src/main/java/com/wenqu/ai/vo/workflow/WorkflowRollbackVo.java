package com.wenqu.ai.vo.workflow;

/** 回滚结果（回滚=以历史版本 DSL 再发一版）。 */
public record WorkflowRollbackVo(String id, int version, int rolledBackTo) {
}
