package com.wenqu.ai.service;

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

    public static boolean isRunnable(RetrievalEvalCase c) {
        if (c == null || Integer.valueOf(0).equals(c.getEnabled())) return false;
        String type = c.getAnswerability() == null ? "answerable_in_scope" : c.getAnswerability();
        boolean pending = c.getNeedsReview() == null || Integer.valueOf(1).equals(c.getNeedsReview());
        return !pending && "answerable_in_scope".equals(type);
    }
}
