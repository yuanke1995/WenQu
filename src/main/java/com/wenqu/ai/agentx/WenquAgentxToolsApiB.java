package com.wenqu.ai.agentx;

import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.chat.TurnRecorder;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import com.wenqu.ai.agent.subagent.SubAgentConsultService;
import com.wenqu.ai.engine.RunChannel;

import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Supplier;

/**
 * WenquAgentxTools 公共 API 第二层：本轮落点、run_code 通道与调用方上下文。
 */
public abstract class WenquAgentxToolsApiB extends WenquAgentxToolsApiA {

    protected final WenquAgentxTurnFactory turnFactory;
    protected final WenquAgentxRunCodeService runCodeService;
    protected final WenquAgentxCallerSupport callerSupport;
    protected final WenquAgentxToolMounter mounter;

    protected WenquAgentxToolsApiB(WenquAgentxBindings bindings, WenquAgentxPolicyService policyService,
                                   WenquAgentxPoolFactory poolFactory, WenquAgentxTurnFactory turnFactory,
                                   WenquAgentxRunCodeService runCodeService,
                                   WenquAgentxCallerSupport callerSupport,
                                   WenquAgentxToolMounter mounter) {
        super(bindings, policyService, poolFactory);
        this.turnFactory = turnFactory;
        this.runCodeService = runCodeService;
        this.callerSupport = callerSupport;
        this.mounter = mounter;
    }

    /**
     * 装本轮落点袋。<b>必须在发起线程调用</b>：身份与本轮检索开关覆盖都是 ThreadLocal，
     * 框架把工具派到自己的弹性线程上，不在这里取快照就拿不到（{@code KnowledgeTools} 同一口径）。
     */
    public WenquAgentxTools.TurnHooks newHooks(ChatCommand cmd, String modelRef, Supplier<String> turnId,
                                               ConcurrentLinkedQueue<String> spills,
                                               SubAgentConsultService.Ledger ledger) {
        return turnFactory.newHooks(cmd, modelRef, turnId, spills, ledger);
    }

    /** 本轮落点袋的便捷重载：自建外溢队列与咨询台账（与 {@code consultService.newLedger()} 同一份新台账）。 */
    public WenquAgentxTools.TurnHooks newHooks(ChatCommand cmd, String modelRef, Supplier<String> turnId) {
        return turnFactory.newHooks(cmd, modelRef, turnId, new ConcurrentLinkedQueue<>(),
                new SubAgentConsultService.Ledger());
    }

    /** 本轮落点装配的入参。 */
    public record TurnSpec(ChatCommand cmd, WenquSourcePool pool, RunChannel channel,
                           ExecutionPolicy policy, WenquAgentxTools.TurnHooks hooks,
                           boolean workspaceMemoryTainted) {
    }

    /**
     * 本轮的落点（引用池/通道/轮号/台账/档位）。引擎在 {@code submit} 之前调它并交给
     * {@link AgentxTurnSlot#begin}；工具在每次调用时从槽位现取。
     */
    public AgentxTurnSlot.Turn newTurn(ChatCommand cmd, WenquSourcePool pool, RunChannel channel,
                                       ExecutionPolicy policy, WenquAgentxTools.TurnHooks hooks) {
        return turnFactory.newTurn(cmd, pool, channel, policy, hooks);
    }

    /**
     * 本轮落点（可按实例状态预置污点）。
     */
    public AgentxTurnSlot.Turn newTurn(TurnSpec spec) {
        return turnFactory.newTurn(spec);
    }

    /**
     * 每轮把脚本子调用通道重新装一遍：轮号、通道、台账、档位都是当轮的。
     */
    public void ensureRunCodeTurn(AgentxTurnSlot slot, ChatCommand cmd) {
        runCodeService.ensureRunCodeTurn(slot, cmd);
    }

    /**
     * 在工具线程上复原「这一轮是谁、这一轮显式改过哪些检索参数」，用完复原回去。
     */
    <T> T asCaller(WenquAgentxTools.TurnHooks hooks, Supplier<T> action) {
        return callerSupport.asCaller(hooks, action);
    }

    /** 沙盒工具的本轮落点（实现见 {@link AgentxToolContexts#sandboxContext}）。 */
    Map<String, Object> sandboxContext(String toolName, AgentxTurnSlot.Turn t) {
        return mounter.sandboxContext(toolName, t);
    }

    /** 每次调用都带上的基础落点（实现见 {@link AgentxToolContexts#withBaseContext}）。 */
    Map<String, Object> withBaseContext(AgentxTurnSlot.Turn t, Map<String, Object> perFamily) {
        return mounter.withBaseContext(t, perFamily);
    }

    /**
     * 咨询卡片要挂的那份「子对话」：按入参里被咨询者的 id 从本轮台账取走（与手写侧同一实现与同一把长度尺）。
     */
    public Map<String, Object> consultCardSubChat(SubAgentConsultService.Ledger ledger, String input) {
        return TurnRecorder.consultCardSubChat(ledger, input);
    }

    /**
     * run_code 起头：开这块扇出面板（每秒把在途与已完成合成一帧下发）。
     */
    public void beginRunCode(WenquAgentxTools.TurnHooks hooks) {
        runCodeService.beginRunCode(hooks);
    }

    /**
     * run_code 收尾：停掉 ticker，并交出卡片要带的两份看板数据（扇出清单 + 这次运行的结构化结果）。
     */
    public Map<String, Object> finishRunCodeCard(WenquAgentxTools.TurnHooks hooks) {
        return runCodeService.finishRunCodeCard(hooks);
    }
}
