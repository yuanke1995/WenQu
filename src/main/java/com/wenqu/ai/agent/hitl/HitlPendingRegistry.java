package com.wenqu.ai.agent.hitl;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 在等人裁决的挂起项登记表（审批/提问/计划三张卡各一张内存表）。
 * 从 {@link HitlDecisionService} 抽出为独立协作者：登记表的唯一持有者仍是服务所在进程内的 Spring 单例。
 */
class HitlPendingRegistry {

    /** 工具执行审批挂起项：approvalId → 等待用户批准（内存态；进程重启即失效，超时自动拒绝） */
    record PendingApproval(String sessionId, String userId, String toolName,
                           CompletableFuture<Boolean> future) {
    }

    /**
     * askUser 挂起项：askId → 等待用户作答的内存唤醒句柄。
     * <p>只有它负责「把答案送回还阻塞着的工具线程」；卡片本体（问题/时限/答案）以 c_ai_tool_approval
     * 为准，所以刷新页面或换设备后仍能查到并作答。进程重启后句柄消失（live=false），此时作答只入审计、
     * 无法送达模型，该轮按超时收尾。
     */
    record PendingAsk(String sessionId, String userId, CompletableFuture<String> future) {
    }

    /** 计划批准挂起项：planApprovalId → 等待用户批准/退回重出（内存态；进程重启后句柄消失，超时按未批准收尾）。
     *  与工具审批/askUser 同一套挂起-恢复管道：内存 future 阻塞流水线线程 + DB 卡片记录 + SSE 卡 + 站内通知 */
    record PendingPlan(String sessionId, String userId,
                       CompletableFuture<HitlDecisionService.PlanDecision> future) {
    }

    final ConcurrentMap<String, PendingApproval> pendingApprovals = new ConcurrentHashMap<>();
    final ConcurrentMap<String, PendingAsk> pendingAsks = new ConcurrentHashMap<>();
    final ConcurrentMap<String, PendingPlan> pendingPlans = new ConcurrentHashMap<>();
}
