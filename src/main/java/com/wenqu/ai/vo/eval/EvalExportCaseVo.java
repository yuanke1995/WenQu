package com.wenqu.ai.vo.eval;

import java.util.List;

/** 用例导出条目（与导入格式同形，可再次导入）。 */
public record EvalExportCaseVo(
        String question,
        List<String> expectedKnowledgeIds,
        List<String> expectedDocIds,
        String note,
        List<String> tags,
        String source,
        Integer humanVerified,
        String answerability,
        String expectedAction,
        List<String> goldFacts,
        Object qrels,
        String viewerPolicy,
        Integer needsReview) {
}
