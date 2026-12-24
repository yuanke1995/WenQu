package com.wenqu.ai.agentx;

import java.util.List;
import java.util.Set;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import io.agentscope.core.state.AgentState;

/**
 * 会话相关能力面：工具组激活集、计划模式与计划裁决瞬时状态、手动压缩。
 */
class FrameworkSessionFeatures {

    private final FrameworkSessionStore store;
    private final TransientSessionState transientState;
    private final FrameworkToolSurface toolSurface;
    private final FrameworkPlanMode planMode;

    FrameworkSessionFeatures(FrameworkSessionStore store, TransientSessionState transientState) {
        this.store = store;
        this.transientState = transientState;
        this.toolSurface = new FrameworkToolSurface(store::heldOrNull, FrameworkSessionStore::key);
        this.planMode = new FrameworkPlanMode(store::heldOrNull, FrameworkSessionStore::key);
    }

    void noteGroupedSurface(String sessionKey, Set<String> names) {
        toolSurface.noteGroupedSurface(sessionKey, names);
    }

    List<String> applyToolSurface(ChatCommand cmd, Set<String> allowed, ExecutionPolicy policy) {
        return toolSurface.applyToolSurface(cmd, allowed, policy);
    }

    List<String> applyToolSurfaceLive(ChatCommand cmd, Set<String> allowed, ExecutionPolicy policy) {
        return toolSurface.applyToolSurfaceLive(cmd, allowed, policy);
    }

    List<String> applyToolSurfaceToState(AgentState state, ChatCommand cmd, Set<String> allowed,
                                         ExecutionPolicy policy) {
        return toolSurface.applyToolSurfaceToState(state, cmd, allowed, policy);
    }

    boolean setPlanMode(ChatCommand cmd, boolean on) {
        return planMode.setPlanMode(cmd, on);
    }

    /** 新的 deep_plan_approval 已落地：退回重出状态结束，等待用户裁决这一版。 */
    void markPlanPending(String sessionKey) {
        if (sessionKey == null) {
            return;
        }
        transientState.clearPlanRevision(sessionKey);
    }

    /** 这一会话此刻是否处于「已提交修改、新稿还没落地」的等待期 */
    boolean isPlanRevising(String sessionKey) {
        return transientState.isPlanRevising(sessionKey);
    }

    /** 最近一次「退回重出」提交的修改意见（产出下一版计划的那条） */
    String peekPlanFeedback(String sessionKey) {
        return transientState.peekPlanFeedback(sessionKey);
    }

    /** 引擎取走并清掉本轮的计划裁决（一次裁决只对应一次定格）。 */
    String takePlanOutcome(String sessionKey) {
        return transientState.takePlanOutcome(sessionKey);
    }

    /** 只看不取：跟随循环要在「还在跑」的时候就知道用户点了继续对话，取走了收尾就没得发帧。 */
    String peekPlanOutcome(String sessionKey) {
        return transientState.peekPlanOutcome(sessionKey);
    }

    /** 记下界面计划状态：退回重出期间 planRevising=true，意见留给下一版的 feedback。 */
    void notePlanOutcomeState(String sessionKey, String outcome, String reason) {
        if (sessionKey == null) {
            return;
        }
        if ("revise".equals(outcome)) {
            transientState.planRevising(sessionKey, true, reason);
        } else {
            transientState.planRevising(sessionKey, false, null);
        }
    }

    /** 计划裁决落库：终态 + 界面计划状态一起写（顺序与既有实现一致）。 */
    void recordPlanOutcome(String sessionKey, String outcome, String reason) {
        transientState.putPlanOutcome(sessionKey, outcome);
        notePlanOutcomeState(sessionKey, outcome, reason);
    }
}
