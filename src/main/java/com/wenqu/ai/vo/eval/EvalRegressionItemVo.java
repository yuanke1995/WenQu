package com.wenqu.ai.vo.eval;

/** 失败样本回归条目（预览与执行共用）。 */
public record EvalRegressionItemVo(
        String caseId,
        String question,
        String answerability,
        String expectedAction,
        String failureKind,
        Double recall5,
        int hitCount,
        int expectedCount,
        String status,
        String warning,
        String existingCaseId,
        boolean selectable) {
}
