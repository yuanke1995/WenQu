package com.wenqu.ai.vo.eval;

import com.fasterxml.jackson.annotation.JsonProperty;

/** 用例列表的分类计数（前端筛选页签角标）。 */
public record EvalCaseCountsVo(
        int all,
        int pending,
        int runnable,
        int evaluable,
        @JsonProperty("answerable_in_scope") int answerableInScope,
        @JsonProperty("unanswerable_in_scope") int unanswerableInScope,
        @JsonProperty("out_of_scope") int outOfScope,
        @JsonProperty("permission_denied") int permissionDenied,
        @JsonProperty("false_premise") int falsePremise,
        int miss,
        int low,
        int stale,
        int unverified,
        int verified,
        int disabled,
        int regression) {
}
