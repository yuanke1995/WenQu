package com.wenqu.ai.agentx;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import com.wenqu.ai.agent.tool.ToolFamily;
import com.wenqu.ai.agent.tool.ToolRegistry;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.knowledge.KnowledgeRetrievalTool;
import com.wenqu.ai.service.agents.ToolAssemblyService;
import lombok.RequiredArgsConstructor;

/**
 * 本轮框架工具装配：工具族 provider 按族挂载、知识工具持有对象与运行中工具面绑定。
 */
@Component
@RequiredArgsConstructor
class WenquAgentxToolCatalog {

    private final ToolAssemblyService toolAssembly;
    private final ToolRegistry toolRegistry;
    private final WenquAgentxPolicyService policyService;
    private final WenquAgentxBindings bindings;
    private final ConfigService configService;
    private final KnowledgeRetrievalTool knowledgeRetrieval;
    private final WenquAgentxToolMounter mounter;

    /**
     * 框架引擎本轮可用的工具持有对象：知识族走问渠自己的 {@code @Tool}（引用注册器与库界直接给），
     * 联网族经适配器复用现有工具定义——**同一批定义**，不在框架侧重写一遍名字与参数说明
     * （工具名与说明是审批、按名黑名单、权限档位共同的判据，重写必然漂移）。
     */
    public List<Object> frameworkTools(WenquAgentxToolsApiC.FrameworkToolsSpec spec) {
        ChatCommand cmd = spec.cmd();
        ExecutionPolicy policy = spec.policy();
        AgentxTurnSlot slot = spec.slot();
        BiConsumer<String, String> onDegrade = spec.onDegrade();
        boolean approvalCanAsk = spec.approvalCanAsk();
        boolean sandboxEnabled = spec.sandboxEnabled();
        boolean mcpEnabled = spec.mcpEnabled();
        // 备工具按「权限全开」的装配档，真给模型看哪几把仍由每轮/切档时的组激活集按生效档位裁。
        var mountPolicy = AgentxToolSurface.mountAllPolicy(policy, approvalCanAsk);
        var mc = toolAssembly.mountContext(new com.wenqu.ai.service.agents.ToolAssemblyService.MountRequest(
                policyService.agentOf(cmd), cmd.getUserId(), cmd.isGuestMode(),
                cmd.branchTurn(), cmd.getWfDepth(), onDegrade, mountPolicy, cmd.getGuestMcpServers(),
                approvalCanAsk, com.wenqu.ai.agent.tool.TurnProvenance.isDirectHuman(cmd) && !cmd.isPlanMode()));
        // 根会话级放行：子轮/团队成员读到的是用户在父轮那张卡上点的「本次会话都允许」。
        // 在装配期取一次（根 id 在开轮前已落库），工具判定时现读 Redis——中途放行也能立刻生效。
        String grantScope = bindings.toolGrantScope(cmd);
        List<Object> holders = new ArrayList<>(turnTools(cmd, slot));
        // 建实例时才能定下来的工具面：脚本子调用要用同一批回调，逐轮只换轮号/通道/台账。
        List<ToolCallback> rawCallbacks = new ArrayList<>();
        Set<String> mcpToolNames = new HashSet<>();
        for (var provider : toolRegistry.providersInFamilyOrder()) {
            var family = provider.family();
            // 聊天档没有沙盒：run_code 这类必须落容器执行的能力整族不挂。
            // 不是执行期拒绝，而是模型压根看不到——与「被禁的能力与不存在不可区分」同一口径。
            if (!sandboxEnabled && family == ToolFamily.SANDBOX) {
                continue;
            }
            // 聊天档不挂 MCP：MCP 是外部进程/网络连接，一个不可达的服务会把开轮拖到超时；
            // 纯问答不需要它，需要外部工具的会话走工作区档。
            if (!mcpEnabled && family == ToolFamily.MCP) {
                continue;
            }
            if (family == ToolFamily.KNOWLEDGE) {
                // 知识族自己走问渠那条 @Tool（框架侧引用注册直接给），但脚本的子调用清单里要有它——
                // 所以只把回调收进本轮原始清单，不再挂进框架 Toolkit。
                if (!policyService.knowledgeDisabledFor(cmd)) {
                    provider.callbacks(mc).forEach(rawCallbacks::add);
                }
                continue;
            }
            // 需要「本轮落点」的两族各自给出：联网的落点是本轮引用池、沙盒是档位与输出通道；
            // 其余族的主链路侧不读 per-call 上下文
            // （框架的 enrichments 只有 KNOWLEDGE/WEBSEARCH/SANDBOX 三条），可直接复用
            if (family == ToolFamily.WEBSEARCH) {
                mounter.mountFrom(new WenquAgentxToolMounter.MountSpec(provider, mc, holders, cmd, slot,
                        rawCallbacks, mcpToolNames, policy, approvalCanAsk, grantScope, name -> {
                            var t = slot.require();
                            // 落点之外再带本轮 hooks 快照：服务商/Key 是个人专属配置（ThreadLocal），
                            // 工具入口据此重放（WebSearchTools.CTX_HOOKS），不带就静默回落平台内置
                            Map<String, Object> ctx = new HashMap<>(2);
                            ctx.put(com.wenqu.ai.service.websearch.WebSearchTools.CTX_SINK, t.pool().sink());
                            if (t.hooks() != null) {
                                ctx.put(com.wenqu.ai.service.websearch.WebSearchTools.CTX_HOOKS, t.hooks());
                            }
                            return ctx;
                        }));
                continue;
            }
            if (family == ToolFamily.SANDBOX) {
                // 沙盒本轮落点给权限档位、输出增量、基建错误、外溢落盘与 run_code 的子调用回程
                mounter.mountFrom(new WenquAgentxToolMounter.MountSpec(provider, mc, holders, cmd, slot,
                        rawCallbacks, mcpToolNames, policy, approvalCanAsk, grantScope,
                        name -> mounter.sandboxContext(name, slot.require())));
                continue;
            }
            if (family == ToolFamily.ASK_USER) {
                // 提问卡换成框架原生实现（AskUserTool）：内置那个靠阻塞 future 等答案，挂起信号又会被
                // Spring AI 包掉——框架内只留一套「等人」，不并存。
                // 分支轮/无交互轮（含团队成员）没有观众：提问卡只会在临时会话里挂到超时，按既有口径不挂。
                if (!cmd.branchTurn() && approvalCanAsk) {
                    holders.add(new AskUserTool());
                }
                mounter.mountFrom(new WenquAgentxToolMounter.MountSpec(provider, mc, holders, cmd, slot,
                        rawCallbacks, mcpToolNames, policy, approvalCanAsk, grantScope, name -> Map.of()));
                continue;
            }
            mounter.mountFrom(new WenquAgentxToolMounter.MountSpec(provider, mc, holders, cmd, slot,
                    rawCallbacks, mcpToolNames, policy, approvalCanAsk, grantScope,
                    name -> contextForFamily(family, cmd)));
        }
        boolean runCodeMounted = rawCallbacks.stream().anyMatch(cb -> cb.getToolDefinition() != null
                && com.wenqu.ai.service.sandbox.SandboxTools.RUN_CODE_TOOL_NAME.equals(cb.getToolDefinition().name()));
        slot.bindSurface(new AgentxTurnSlot.Surface(List.copyOf(rawCallbacks), Set.copyOf(mcpToolNames),
                runCodeMounted));
        return holders;
    }

    /** 目标模式工具族的调用期上下文：直接人类轮证明 + 本轮智能体 id；其余族空表。 */
    private static Map<String, Object> contextForFamily(ToolFamily family, ChatCommand cmd) {
        if (family != ToolFamily.GOAL || cmd == null) {
            return Map.of();
        }
        Map<String, Object> ctx = new HashMap<>(2);
        ctx.put(com.wenqu.ai.agent.tool.provider.GoalToolProvider.CTX_DIRECT_HUMAN,
                com.wenqu.ai.agent.tool.TurnProvenance.isDirectHuman(cmd) && !cmd.isPlanMode() && !cmd.isPlanMode());
        ctx.put(com.wenqu.ai.agent.tool.provider.GoalToolProvider.CTX_AGENT_ID,
                cmd.getAgentId() == null ? "" : cmd.getAgentId());
        return ctx;
    }

    /**
     * 交给框架 Toolkit 的工具持有对象（框架反射收集 {@code @Tool}，schema 由框架生成）。
     * <p>库界口径与主链路一致：只有免登录分享轮才是权限墙，登录轮按使用者可见库收口。
     */
    public List<Object> turnTools(ChatCommand cmd, AgentxTurnSlot slot) {
        // 纯角色智能体（knowledge_disabled=1）：整条不挂知识检索工具。挂上了再指望模型不用，
        // 是「配了没生效」的另一种写法——用户勾了不使用知识库，就不该再看到检索命中与引用角标
        if (policyService.knowledgeDisabledFor(cmd)) {
            return List.of();
        }
        // 身份快照、配置覆盖、库界、引用注册器全部在工具调用时从当轮槽位取（见 KnowledgeTools）。
        // 建实例时只捕获会话级的 slot，不捕获那一轮的任何对象。
        return List.of(new WenquAgentxTools.KnowledgeTools(knowledgeRetrieval, configService, slot));
    }
}
