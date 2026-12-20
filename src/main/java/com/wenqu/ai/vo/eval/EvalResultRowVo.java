package com.wenqu.ai.vo.eval;

/** 逐题结果行（明细与对比共用；JSON 列已解析为结构）。 */
public record EvalResultRowVo(
        String id,
        String groupName,
        String groupMode,
        String caseId,
        String question,
        String answerability,
        String expectedAction,
        Object expectedIds,
        Object hits,
        Object recallAtK,
        Double mrr,
        Integer firstRank,
        Integer expectedCount,
        Integer hitCount,
        Integer judgeCovered,
        String judgeNote,
        String error,
        Long latencyMs) {
}
