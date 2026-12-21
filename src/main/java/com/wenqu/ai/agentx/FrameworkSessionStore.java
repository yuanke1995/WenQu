package com.wenqu.ai.agentx;

import com.wenqu.ai.agent.chat.ChatCommand;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * 框架会话常驻状态容器：连接实例、沙盒标记、待办归属、各类按会话登记的闸与槽位。
 */
final class FrameworkSessionStore {

    /** 常驻实例。 */
    final Map<String, FrameworkSessions.Held> held = new ConcurrentHashMap<>();
    final ConcurrentLinkedDeque<String> order = new ConcurrentLinkedDeque<>();
    /**
     * 本会话最近一次建实例时<b>沙盒装配是否成功</b>（key 与 {@link #held} 同一套）。
     */
    final Map<String, Boolean> sandboxAttached = new ConcurrentHashMap<>();
    /** 待办 → 所属会话：{@code /tool-approval/{approvalId}} 只带得到审批号，得靠它找回是哪条会话。 */
    final Map<String, String> pendingOwner = new ConcurrentHashMap<>();
    final Map<String, AgentxStepBudget> stepBudgets = new ConcurrentHashMap<>();
    final Map<String, AgentxRepeatGuard> repeatGuards = new ConcurrentHashMap<>();
    final Map<String, MeteredModel> chatModels = new ConcurrentHashMap<>();
    final Map<String, AgentxFrameworkToolGate> frameworkToolGates = new ConcurrentHashMap<>();
    final Map<String, AgentxTurnSlot> turnSlots = new ConcurrentHashMap<>();
    final Map<String, Boolean> followers = new ConcurrentHashMap<>();
    final Set<String> staleConfigKeys = ConcurrentHashMap.newKeySet();

    /** 取（必要时创建）这条会话的当前轮槽位。 */

    AgentxTurnSlot turnSlot(String sessionKey) {
        return turnSlots.computeIfAbsent(sessionKey, k -> new AgentxTurnSlot());
    }

    /** 会话键 → 进程内实例（工具面协作者的回调落点）。 */
    FrameworkSessions.Held heldOrNull(String sessionKey) {
        return sessionKey == null ? null : held.get(sessionKey);
    }

    static String key(ChatCommand cmd) {
        return (cmd.getUserId() == null ? "guest" : cmd.getUserId()) + "|" + cmd.getSessionId();
    }
}
