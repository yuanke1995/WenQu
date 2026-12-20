package com.wenqu.ai.vo.eval;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** 用例表格行（联表标题、失效标记、质量标记、最近一次运行指标）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record EvalCaseRowVo(
        String id,
        String setId,
        String question,
        List<String> expectedKnowledgeIds,
        List<String> expectedDocIds,
        List<EvalExpectedTitleVo> expectedTitles,
        List<String> staleIds,
        String note,
        List<String> tags,
        String source,
        Integer humanVerified,
        String answerability,
        String expectedAction,
        Object qrels,
        List<String> goldFacts,
        String viewerPolicy,
        Integer needsReview,
        Integer enabled,
        String quality,
        LocalDateTime createTime,
        Double lastRecall5,
        Integer lastFirstRank) {
}
