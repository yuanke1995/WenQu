package com.wenqu.ai.vo.eval;

/** 追问改写评估的单题明细。 */
public record EvalFollowupCaseVo(
        String question,
        int expected,
        boolean applied,
        String rewritten,
        String skipReason,
        Double baselineRecall5,
        Double rewriteRecall5) {
}
