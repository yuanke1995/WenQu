package com.wenqu.ai.vo.eval;

import java.util.List;
import java.util.Map;

/** 追问改写评估结果（基线 vs 改写 两组指标）。 */
public record EvalFollowupVo(
        String sessionId,
        int caseCount,
        int appliedCount,
        long avgRewriteMs,
        Map<String, Double> baseline,
        Map<String, Double> rewrite,
        double deltaRecall5,
        List<EvalFollowupCaseVo> cases) {
}
