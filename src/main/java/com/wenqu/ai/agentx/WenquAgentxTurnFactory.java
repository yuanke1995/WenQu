package com.wenqu.ai.agentx;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.context.RetrievalScopeService;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import com.wenqu.ai.agent.subagent.SubAgentConsultService;
import com.wenqu.ai.engine.RunChannel;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.knowledge.KnowledgeRetrievalTool;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;

/**
 * 本轮落点与快照装配：TurnHooks、Turn、记忆历史懒加载与 @ 知识库提及解析。
 */
@Component
@RequiredArgsConstructor
class WenquAgentxTurnFactory {

    private final RetrievalScopeService retrievalScope;
    private final ConfigService configService;
    private final SessionService sessionService;
    private final WenquAgentxPolicyService policyService;

    /**
     * 装本轮落点袋。<b>必须在发起线程调用</b>：身份与本轮检索开关覆盖都是 ThreadLocal，
     * 框架把工具派到自己的弹性线程上，不在这里取快照就拿不到（{@code KnowledgeTools} 同一口径）。
     */
    public WenquAgentxTools.TurnHooks newHooks(ChatCommand cmd, String modelRef, Supplier<String> turnId,
                                               ConcurrentLinkedQueue<String> spills,
                                               SubAgentConsultService.Ledger ledger) {
        return new WenquAgentxTools.TurnHooks(cmd.getSessionId(), cmd.getUserId(), modelRef, turnId, spills, ledger,
                RequestUser.snapshot(), configService.currentOverrides(), configService.currentUserOverrides(),
                new WenquAgentxTools.RunCodeHolder(), new WenquAgentxTools.StepTrack(),
                new WenquAgentxTools.InfraTrack(), cmd.getQuestion(), memoHistory(cmd.getSessionId()));
    }

    /**
     * 最近 3 轮对话的懒加载快照：首次取用才读 MySQL（一轮不检索就不花这次查询），
     * 同轮多次检索复用同一份；{@code getRecentHistory} 返回 null 表示读取失败（与「无历史」区分）。
     */
    private Supplier<List<Map<String, Object>>> memoHistory(String sessionId) {
        return new Supplier<>() {
            private boolean loaded;
            private List<Map<String, Object>> value;

            @Override
            public synchronized List<Map<String, Object>> get() {
                if (!loaded) {
                    loaded = true;
                    value = sessionService.getRecentHistory(sessionId, 3);
                }
                return value;
            }
        };
    }

    /**
     * 本轮的落点（引用池/通道/轮号/台账/档位）。引擎在 {@code submit} 之前调它并交给
     * {@link AgentxTurnSlot#begin}；工具在每次调用时从槽位现取。
     */
    public AgentxTurnSlot.Turn newTurn(ChatCommand cmd, WenquSourcePool pool, RunChannel channel,
                                       ExecutionPolicy policy, WenquAgentxTools.TurnHooks hooks) {
        return newTurn(new WenquAgentxToolsApiB.TurnSpec(cmd, pool, channel, policy, hooks, false));
    }

    /**
     * 本轮落点（可按实例状态预置污点）。
     * <p>{@code workspaceMemoryTainted} 取自会话槽位：实例装配时注入了 .wenqu/MEMORY.md，
     * 本轮一开场就该按「上下文里已有可编辑资料」处理，不能等模型先读一次文件才收紧。
     */
    public AgentxTurnSlot.Turn newTurn(WenquAgentxToolsApiB.TurnSpec spec) {
        ChatCommand cmd = spec.cmd();
        WenquSourcePool pool = spec.pool();
        RunChannel channel = spec.channel();
        ExecutionPolicy policy = spec.policy();
        WenquAgentxTools.TurnHooks hooks = spec.hooks();
        boolean workspaceMemoryTainted = spec.workspaceMemoryTainted();
        var override = cmd.getAgentConfigOverride();
        // 登录父轮默认不限库；本轮显式指定 kbIds 时必须形成围墙，否则 patch 静默无效。
        boolean walledByOverride = override != null && override.knowledge() != null
                && override.knowledge().hasKbIds();
        var scope = retrievalScope.resolve(policyService.agentOf(cmd), cmd.getUserId(),
                cmd.isGuestMode() || walledByOverride, cmd.getParentScopeKbIds());
        Set<String> mentionedKbIds = mentionedKbIdsOf(cmd);
        // @ 知识库提及的收窄：向量路的 kbIds 只在「没有围墙域」时收成点名的库——围墙域原样保留，
        // 域外被点名的库不因提及越界；kbFilter 编译进 filter.kbIds 下推，命中块所属库必须落在
        // 点名集合里（关键词路与图扩展同样生效，不再留「召回后再剔」的口子）。
        if (!mentionedKbIds.isEmpty()) {
            // filter 必须原样带过去：这里重建 KbScope 时漏掉它，@ 了任一知识库就把智能体级标签/范围收窄悄悄关掉
            scope = new KnowledgeRetrievalTool.KbScope(
                    scope.kbIds() == null ? mentionedKbIds : scope.kbIds(),
                    mentionedKbIds, scope.filter());
        }
        AgentxTaint taint = new AgentxTaint();
        if (workspaceMemoryTainted) {
            taint.mark("workspace-memory");
        }
        return new AgentxTurnSlot.Turn(hooks.turnId().get(), pool, channel, hooks, policy, scope, taint, cmd);
    }

    /** 本轮 @ 提及里 kb 类型的 id 集合（保序去重；无提及返回空集）。 */
    private static Set<String> mentionedKbIdsOf(ChatCommand cmd) {
        var ms = cmd.getMentions();
        if (ms == null || ms.isEmpty()) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (var m : ms) {
            if (m != null && "kb".equals(m.getType()) && m.getId() != null && !m.getId().isBlank()) {
                out.add(m.getId());
            }
        }
        return out;
    }
}
