package com.wenqu.ai.agentx;

import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import com.wenqu.ai.service.workspace.EffectiveWorkspace;
import com.wenqu.ai.service.goal.GoalService;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.agentx.turn.TurnSessionGateway;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.session.AgentSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;


/**
 * 续跑轮的实例与会话状态（从 AgentxContinuationOpener 抽出）：开/复用常驻实例、收拾上一轮遗留、
 * 把三道按轮闸归零。
 *
 * <p>实例键用完整引用 + 档位 + 工作区 key：换供应商、切档、切工作区都必须重建实例。
 * 建实例失败按「接不动」处理（返回 null），调用方据此如实报失效而不是静默什么都没发生。
 *
 * @author yuanke
 */
@Slf4j
@RequiredArgsConstructor
public class AgentxContinuationSession {

    private final FrameworkSessions sessions;
    private final WenquAgentxTools tools;
    private final GoalService goalService;
    private final TurnSessionGateway sessionGateway;

    /** 建实例（引擎实现）：与 {@link AgentxSessionOpener.BuildAgentFn} 共用 BuildSpec 入参。 */
    @FunctionalInterface
    public interface BuildFn {
        HarnessAgent apply(AgentxSessionOpener.BuildSpec spec);
    }

    /** open 参数包：命令/引用/路由/策略/钩子/绑定/槽位/沙盒开关/工作区/建实例回调。 */
    public record OpenSpec(ChatCommand cmd, String ref, ModelRegistryService.ModelRoute route,
                           ExecutionPolicy policy, WenquAgentxTools.TurnHooks hooks, AgentBinding binding,
                           AgentxTurnSlot slot, boolean sandboxWanted, EffectiveWorkspace ew,
                           BuildFn buildAgent) {
    }

    /** 取当前仍持有的会话实例（父轮等待子轮期间保留），没有返回 null。 */
    public AgentSession peekHeld(String userId, String sessionId) {
        return sessions.peek(userId, sessionId);
    }

    public AgentSession open(OpenSpec spec) {
        ChatCommand cmd = spec.cmd();
        String ref = spec.ref();
        ModelRegistryService.ModelRoute route = spec.route();
        ExecutionPolicy policy = spec.policy();
        WenquAgentxTools.TurnHooks hooks = spec.hooks();
        AgentBinding binding = spec.binding();
        AgentxTurnSlot slot = spec.slot();
        boolean sandboxWanted = spec.sandboxWanted();
        EffectiveWorkspace ew = spec.ew();
        BuildFn buildAgent = spec.buildAgent();
        String wsKey = ew == null ? "" : ew.key();
        try {
            return sessions.open(cmd, ref,
                    binding.key() + "|sb=" + (sandboxWanted ? "1" : "0") + "|ws=" + wsKey,
                    ctx -> buildAgent.apply(new AgentxSessionOpener.BuildSpec(cmd, policy, route, hooks,
                            binding, slot, sandboxWanted, ew)),
                    sandboxWanted);
        } catch (Exception e) {
            log.warn("[agentx] 重建会话失败 session={}: {}", cmd.getSessionId(), e.toString());
            return null;
        }
    }

    /** 收拾「上一轮没被框架记成结束」的遗留，并把三道按轮闸归零。 */
    public void warm(ChatCommand cmd, AgentSession session, String turnId, boolean recover,
                     WenquAgentxTools tools) {
        if (recover) {
            // 冷恢复：封存上一进程残留写者并把未决工具标成中断，再归档停滞旧轮，
            // 否则上一进程持有的任务/工具调用永远不结算，父轮续跑会一直停在 RUNNING。
            sessionGateway.recoverInterruptedSession(session, turnId);
            sessionGateway.reconcileStalledTurn(session, cmd.getSessionId(), sessions::abandoned);
        }
        String key = sessions.key(cmd);
        AgentxStepBudget stepBudget = sessions.stepBudget(key);
        if (stepBudget != null) {
            stepBudget.beginTurn(turnId, tools.maxToolSteps(cmd), (code, message) -> {
            }, text -> sessions.steer(cmd.getUserId(), cmd.getSessionId(), text));
        }
        AgentxRepeatGuard repeatGuard = sessions.repeatGuard(key);
        if (repeatGuard != null){ repeatGuard.beginTurn(null); }
        AgentxFrameworkToolGate toolGate = sessions.frameworkToolGate(key);
        if (toolGate != null) {
            toolGate.beginTurn(turnId);
            toolGate.setCompletionCheck(goalService.isCompletionCheck(turnId));
        }
    }

    /** 续跑轮和正常轮共用同一道工具组闸。 */
    public void warnSurface(ChatCommand cmd, ExecutionPolicy policy, com.wenqu.ai.engine.RunChannel channel) {
        for (String surfaceProblem : sessions.applyToolSurface(cmd, tools.turnGroupedNames(cmd, policy), policy)) {
            channel.emit(com.wenqu.ai.engine.RunEventType.WARN, surfaceProblem);
        }
    }

    /** 目标轮按轮 reconcile 计划位：首轮进、其余轮退清上一轮残留（与手动计划模式同一道门禁）。
     *  只在 warm 之后、submit 之前调用，确保没有活写者时再做持久化状态写。 */
    public void engagePlan(ChatCommand cmd, boolean planFirst, com.wenqu.ai.engine.RunChannel channel) {
        if (!planFirst) {
            sessions.setPlanMode(cmd, false);
            return;
        }
        boolean engaged = sessions.setPlanMode(cmd, true);
        log.info("[GOAL] 第 1 轮进入计划位: session={} engaged={}", cmd.getSessionId(), engaged);
        if (!engaged) {
            channel.emit(com.wenqu.ai.engine.RunEventType.WARN, "计划模式未能启用（框架侧未进入计划位），本轮直接执行");
        }
    }
}
