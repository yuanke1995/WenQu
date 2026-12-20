package com.wenqu.ai.vo.workflow;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/** DSL 校验 + 编译 dry-run 结果（结构错误逐条、是否编译通过、节点/边数量）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record WorkflowValidateVo(
        List<String> errors,
        boolean compiled,
        Integer nodeCount,
        Integer edgeCount,
        String compileError) {
}
