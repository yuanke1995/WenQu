package com.wenqu.ai.vo.eval;

/** 两次运行逐题对比行。 */
public record EvalCompareRowVo(
        String question,
        int aRank,
        int bRank,
        double aRecall5,
        double bRecall5,
        String verdict,
        String note) {
}
