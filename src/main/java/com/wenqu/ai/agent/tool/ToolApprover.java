package com.wenqu.ai.agent.tool;

/**
 * 人在回路审批通道（问人，不是平台裁决）。
 * <p>
 * 与 {@link ToolGuard} 分开的理由：守卫是平台自己的不可协商闸，审批是要等一个活人回话的动作，
 * 它有通知、有落库审计、还有「根本没人能答」这种状态。把几种结局塞进一个 boolean
 * （迁移前就是 {@code CompletableFuture<Boolean>}）会丢掉可观测性：用户看不到「取消」与「拒绝」
 * 的区别，运维也分不清是审批卡没人点还是审批被否。
 *
 * @author yuanke
 */
public interface ToolApprover {

    /** 请用户批准一次调用（等到有裁决或本轮被叫停；人在回路等待不设时限）。 */
    Outcome approve(ToolInvocation inv);

    /** 审批结局（对齐业界 runtime 的通行划分：allowed-once / rejected / cancelled / unavailable） */
    enum Outcome {
        /** 用户批准，仅对本次调用有效 */
        ALLOWED,
        /** 用户明确拒绝 */
        REJECTED,
        /** 本轮已被用户叫停，等待中止 */
        CANCELLED,
        /** 压根没有可应答的人（工作流后台节点、定时任务、无 SSE 通道） */
        UNAVAILABLE
    }
}
