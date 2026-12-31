package com.wenqu.ai.agentx;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import io.agentscope.core.session.SessionEvent;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.session.AgentSession;

/**
 * FrameworkSessions 公共 API 第一层：状态查询、能力面、生命周期、待办与跟随位。
 */
public abstract class FrameworkSessionsApiA {

    protected final FrameworkSessionStore store;
    protected final FrameworkSessionLookup lookup;
    protected final FrameworkSessionFeatures features;
    protected final FrameworkSessionLifecycle lifecycle;
    protected final FrameworkPendingService pending;

    protected FrameworkSessionsApiA(FrameworkSessionStore store, FrameworkSessionLookup lookup,
                                    FrameworkSessionFeatures features, FrameworkSessionLifecycle lifecycle,
                                    FrameworkPendingService pending) {
        this.store = store;
        this.lookup = lookup;
        this.features = features;
        this.lifecycle = lifecycle;
        this.pending = pending;
    }

    /** 取（必要时创建）这条会话的当前轮槽位。开轮与建实例都认同一份。 */
    public AgentxTurnSlot turnSlot(ChatCommand cmd) {
        return store.turnSlot(FrameworkSessionStore.key(cmd));
    }

    /** 按会话键取槽位；没有就创建一个（续跑/接回那条路手里只有 key）。 */
    public AgentxTurnSlot turnSlot(String sessionKey) {
        return store.turnSlot(sessionKey);
    }

    /**
     * 按「谁 + 哪条会话」取<b>当前进程内</b>的框架会话实例（只读，不新建、不建实例）。
     */
    public AgentSession peek(String userId, String sessionId) {
        return lookup.peek(userId, sessionId);
    }

    /**
     * 取这条会话当前进程里的框架实例（目标同步/验收要往<b>活状态</b>上写）。
     */
    public HarnessAgent agentOf(String userId, String sessionId) {
        return lookup.agentOf(userId, sessionId);
    }

    /** 本轮新出现的待办登记归属，供答复端点找回会话。 */
    public void notePending(String sessionKey, Map<String, SessionEvent> pendingEvents) {
        pending.notePending(sessionKey, pendingEvents);
    }

    /**
     * 占住这一条会话的跟随位：占到才该起一轮续跑（占不到说明已经有人在跟，不该有两个循环读同一条会话——
     * 那会各落一条助手消息）。
     */
    public boolean reserveFollower(String sessionKey) {
        return pending.reserveFollower(sessionKey);
    }

    /**
     * 开新一轮问答时强制占位：这一路是权威的提问者（轮级互斥已经保证同会话同时只有一轮在答），
     * 不能因为上一轮的续跑还没让位就不跟。
     */
    public void claimFollower(String sessionKey) {
        pending.claimFollower(sessionKey);
    }

    /** 跟随循环退出（正常收尾、超时、叫停都算）：让位，之后再有答复就补起一个新的。 */
    public void releaseFollower(String sessionKey) {
        pending.releaseFollower(sessionKey);
    }

    public boolean hasFollower(String sessionKey) {
        return pending.hasFollower(sessionKey);
    }

    /**
     * 当前进程里活着的框架会话的工具表（系统巡检用）。
     * <p>只读快照，不新建实例：巡检要答的是「这个进程里挂着的会话有没有漏闸」，
     * 为了看一眼就建实例等于凭空多一份状态。
     */
    public List<Toolkit> liveToolkits() {
        return lookup.liveToolkits();
    }

    /** 新的 deep_plan_approval 已落地：退回重出状态结束，等待用户裁决这一版。 */
    public void markPlanPending(String sessionKey) {
        features.markPlanPending(sessionKey);
    }

    /** 这一会话此刻是否处于「已提交修改、新稿还没落地」的等待期 */
    public boolean isPlanRevising(String sessionKey) {
        return features.isPlanRevising(sessionKey);
    }

    /** 最近一次「退回重出」提交的修改意见（产出下一版计划的那条） */
    public String peekPlanFeedback(String sessionKey) {
        return features.peekPlanFeedback(sessionKey);
    }

    /** 引擎取走并清掉本轮的计划裁决（一次裁决只对应一次定格）。 */
    public String takePlanOutcome(String sessionKey) {
        return features.takePlanOutcome(sessionKey);
    }

    /** 只看不取：跟随循环要在「还在跑」的时候就知道用户点了继续对话，取走了收尾就没得发帧。 */
    public String peekPlanOutcome(String sessionKey) {
        return features.peekPlanOutcome(sessionKey);
    }

    /**
     * 这张待办此刻是否真能被答（进程内还持有那条会话）。
     */
    public boolean isLive(String requestId) {
        return pending.isLive(requestId);
    }

    /**
     * 提问卡前台等待到点、已按 pending 把说明送回模型：这一行不作废，落成 {@code CONTINUED}
     */
    public void markAskContinued(String requestId, String notice) {
        pending.markAskContinued(requestId, notice);
    }

    /**
     * 这条会话当前挂着的第一个框架待办 requestId（团队消息等待用）：
     * team_wait 挂起后，后来的成员消息要据此 respond 恢复那一轮。没有待办返回 null。
     */
    public String pendingRequestIdOf(String userId, String sessionId) {
        return pending.pendingRequestIdOf(userId, sessionId);
    }

    /**
     * 等待预算用尽或用户叫停：把这条会话还挂着的待办落成终态并摘掉归属。
     */
    public void markPendingTerminal(String userId, String sessionId, String status) {
        pending.markPendingTerminal(userId, sessionId, status);
    }

    public void markPendingTerminal(String sessionKey, String status) {
        pending.markPendingTerminal(sessionKey, status);
    }

    public boolean hasPendingForSession(String sessionId) {
        return pending.hasPendingForSession(sessionId);
    }

    /** 按待办 ID 收口（重启后 pendingOwner 已丢仍可用）。 */
    public void markPendingTerminalByIds(Collection<String> requestIds, String status) {
        pending.markPendingTerminal(requestIds, status);
    }

    /**
     * 这些待办在问渠侧是不是都已经没人能答了（记录已落终态，或压根没落过库）。
     */
    public boolean abandoned(Collection<String> requestIds) {
        return pending.abandoned(requestIds);
    }

    /**
     * 按「这一轮」进出计划模式。实例是按会话常驻的，所以计划模式不能在 build 期定死；
     * 框架给的是 {@code enterPlanMode(userId, sessionId)} 这一对显式开关，用完必须退出，
     * 否则下一条不想要计划的轮会继承它。
     *
     * @return 这一轮计划模式最终是否真的处于激活位（on=true 时若没能进入即返回 false）
     */
    public boolean setPlanMode(ChatCommand cmd, boolean on) {
        return features.setPlanMode(cmd, on);
    }

    /**
     * 这条会话<b>当前生效</b>的那份框架摘要：只读进程内活实例的框架状态，绝不新建实例。
     */
    public CompactionViews.CompactionSummary liveCompactionSummary(String userId, String sessionId) {
        return lookup.liveCompactionSummary(userId, sessionId);
    }

    /**
     * 丢掉某会话的常驻实例，让下一轮按最新配置重建（会话状态在 stateStore，历史不丢）。
     */
    public void evictSession(String userId, String sessionId) {
        lifecycle.evictSession(userId, sessionId);
    }

    /** 登记一次强制压缩并丢掉常驻实例（下一轮会带新配置重建；会话状态在 stateStore 里，不丢历史）。 */
    public void requestCompact(String userId, String sessionId, String instruction) {
        lifecycle.requestCompact(userId, sessionId, instruction);
    }

    /**
     * 取走并清掉这次强制压缩（一次请求只对应一次生效）。
     */
    public String takeCompactRequest(String sessionKey) {
        return lifecycle.takeCompactRequest(sessionKey);
    }

    /**
     * 标「下一次开轮重建」：配合 {@code takeCompactRequest} 的强制压缩用。
     */
    public void markRebuildAfterCompact(String sessionKey) {
        lifecycle.markRebuildAfterCompact(sessionKey);
    }

    public void markConfigStale(String uid) {
        lifecycle.markConfigStale(uid);
    }

    /**
     * 标「全部活跃会话下一轮重建」——用于**平台级**且只能在 build 期定的配置变化。
     */
    public void markAllConfigStale() {
        lifecycle.markAllConfigStale();
    }

    /**
     * 关掉某个用户的全部常驻实例（清空长期记忆/删除账号时用）。
     *
     * @return 关掉的实例数
     */
    public int evictUser(String uid) {
        return lifecycle.evictUser(uid);
    }

    /** 建实例时登记这一路会话的步数预算闸（引擎在 {@code buildAgent} 里回调）。 */
    public void noteStepBudget(String sessionKey, AgentxStepBudget budget) {
        if (sessionKey != null && budget != null) {
            store.stepBudgets.put(sessionKey, budget);
        }
    }

    /** 取这一轮所属实例的步数预算闸；实例还没建出来时返回 null（开轮即会建，不该长期为空）。 */
    public AgentxStepBudget stepBudget(String sessionKey) {
        return store.stepBudgets.get(sessionKey);
    }

    /** 建实例时登记这一路会话的重复调用闸（与 {@link #noteStepBudget} 同一套登记口）。 */
    public void noteRepeatGuard(String sessionKey, AgentxRepeatGuard guard) {
        if (sessionKey != null && guard != null) {
            store.repeatGuards.put(sessionKey, guard);
        }
    }

    /** 取这一轮所属实例的重复调用闸；实例还没建出来时返回 null。 */
    public AgentxRepeatGuard repeatGuard(String sessionKey) {
        return store.repeatGuards.get(sessionKey);
    }

    /** 建实例时登记这一路会话的主链模型包装器（引擎在 {@code buildAgent} 里回调）。 */
    public void noteChatModel(String sessionKey, MeteredModel model) {
        if (sessionKey != null && model != null) {
            store.chatModels.put(sessionKey, model);
        }
    }

    /** 这一路会话的主链模型包装器；实例没建出来时返回 null（本轮没有模型调用，也就没有断流可判）。 */
    public MeteredModel chatModel(String sessionKey) {
        return store.chatModels.get(sessionKey);
    }

    /**
     * 登记这条会话的框架工具档位闸。
     */
    public void noteFrameworkToolGate(String sessionKey, AgentxFrameworkToolGate gate) {
        if (sessionKey != null && gate != null) {
            store.frameworkToolGates.put(sessionKey, gate);
        }
    }

    /** 取这一轮所属实例的框架工具档位闸；实例还没建出来时返回 null。 */
    public AgentxFrameworkToolGate frameworkToolGate(String sessionKey) {
        return store.frameworkToolGates.get(sessionKey);
    }

    /**
     * 把这句话插进此刻正在跑的那一轮（框架原生 steer，运行中插话）。
     */
    public String steer(String userId, String sessionId, String modelText) {
        return lookup.steer(userId, sessionId, modelText);
    }

    /**
     * 带图的插话：图片以 data URL 在<b>内存里</b>拼成多模态消息，不落盘——交付成功之后才由调用方落库，
     * 框架拒收时不能留下孤儿图片文件。
     */
    public String steer(String userId, String sessionId, String modelText,
                        List<String> imageDataUrls, boolean visionCapable) {
        return lookup.steer(userId, sessionId, modelText, imageDataUrls, visionCapable);
    }

    /**
     * 这条会话常驻实例的模型引用：插话要按「这一轮能不能读图」决定送不送图片。
     * @return null=这条会话当前没有进程内实例（插话本来也会被框架拒绝）
     */
    public String modelRefOf(String userId, String sessionId) {
        return lookup.modelRefOf(userId, sessionId);
    }

    public void interrupt(ChatCommand cmd) {
        var h = store.held.get(FrameworkSessionStore.key(cmd));
        if (h != null) {
            h.session().interrupt();
        }
    }

    public String key(ChatCommand cmd) {
        return FrameworkSessionStore.key(cmd);
    }

    /**
     * 本会话这一轮建实例时沙盒是否装配成功。
     * 只在 <b>build 期间</b>有意义：openLocked 在调 agentFactory 之前写，引擎在 buildAgent 里读。
     */
    public boolean sandboxAttached(String sessionKey) {
        return Boolean.TRUE.equals(store.sandboxAttached.get(sessionKey));
    }

    /** 这条会话当前是否有常驻实例（续跑轮判档位时用：有实例就沿用它上一次的档位）。 */
    public boolean hasHeld(String sessionKey) {
        return store.held.containsKey(sessionKey);
    }

    public void noteGroupedSurface(String sessionKey, Set<String> names) {
        features.noteGroupedSurface(sessionKey, names);
    }

    public List<String> applyToolSurface(ChatCommand cmd, Set<String> allowed, ExecutionPolicy policy) {
        return features.applyToolSurface(cmd, allowed, policy);
    }

    /** 活轮内工具面：只改内存里的激活集（轮开着时写租约被占，落库会被拒）。 */
    public List<String> applyToolSurfaceLive(ChatCommand cmd, Set<String> allowed, ExecutionPolicy policy) {
        return features.applyToolSurfaceLive(cmd, allowed, policy);
    }

    /** 把工具面写到调用方手里的 AgentState 上（onActing 的 RuntimeContext 里那份活状态）。 */
    public List<String> applyToolSurfaceToState(io.agentscope.core.state.AgentState state, ChatCommand cmd,
                                                Set<String> allowed, ExecutionPolicy policy) {
        return features.applyToolSurfaceToState(state, cmd, allowed, policy);
    }

    /**
     * 手动 /compact：有活实例就地压并写回，没有则排到下一次提问前（实现见 {@link FrameworkCompaction}）。
     */
    public Map<String, Object> compactNow(String userId, String sessionId, String instruction) {
        return lifecycle.compactNow(userId, sessionId, instruction);
    }

}
