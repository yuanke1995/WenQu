package com.wenqu.ai.service.eval;

import com.wenqu.ai.model.RetrievalEvalCase;

/**
 * 检索评估用例是否进入正式指标的唯一判定口径。
 *
 * <p>运行器、列表计数与启动校验都调用这里，避免前端和后台对「待确认题能不能跑」
 * 各说各话。</p>
 */
public final class RetrievalEvalCasePolicy {

    private RetrievalEvalCasePolicy() {
    }

    /** 可进入运行：启用且已人工确认，所有 answerability 都算（分层指标会分别处理）。 */
    public static boolean isEvaluable(RetrievalEvalCase c) {
        if (c == null || Integer.valueOf(0).equals(c.getEnabled())){ return false; }
        return c.getNeedsReview() != null && Integer.valueOf(0).equals(c.getNeedsReview());
    }

    /** 进入 recall / MRR / nDCG 的口径：可运行且必须有答案。 */
    public static boolean isRunnable(RetrievalEvalCase c) {
        if (!isEvaluable(c)){ return false; }
        String type = c.getAnswerability() == null ? "answerable_in_scope" : c.getAnswerability();
        return "answerable_in_scope".equals(type);
    }
}
