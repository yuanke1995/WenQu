package com.wenqu.ai.agent.hitl;

/**
 * 执行计划卡的裁决：登录端、游客分享、开放运行 v1 共用同一份语义。
 * <p>送模型的理由、框架终态词、成功提示都从这一处派生，不再在三个入口各写一遍。
 */
public record PlanDecision(boolean approved, boolean revise, boolean supersede, String plan) {

    private static final String SUPERSEDE_FALLBACK_REASON = "用户带着修改意见继续对话，本版计划作废";

    public static PlanDecision of(boolean approved, boolean revise, boolean supersede, String plan) {
        return new PlanDecision(approved, revise, supersede, plan);
    }

    /** 送模型的理由：修订/继续对话带用户意见，拒绝固定说明，批准为空 */
    public String reason() {
        if (revise) {
            return plan;
        }
        if (supersede) {
            return plan == null || plan.isBlank() ? SUPERSEDE_FALLBACK_REASON : plan;
        }
        return approved ? null : "用户拒绝了这版计划";
    }

    /** 框架侧终态词：approve / revise / supersede / reject */
    public String outcome() {
        if (approved) {
            return "approve";
        }
        if (supersede) {
            return "supersede";
        }
        return revise ? "revise" : "reject";
    }

    /** 登录端成功提示 */
    public String userMessage() {
        if (approved) {
            return "已批准，按计划执行";
        }
        if (supersede) {
            return "本版计划已作废（继续对话见新计划）";
        }
        return revise ? "已按你的意见修改计划" : "已取消本轮";
    }
}
