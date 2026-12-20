package com.wenqu.ai.vo.eval;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 用例写入结果：新增/更新/删除/导入/差评回流共用（按分支省略无关键）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record EvalCaseMutationVo(
        Boolean updated,
        Boolean deleted,
        Boolean added,
        String reason,
        String caseId,
        Integer expected,
        Integer skipped) {
}
