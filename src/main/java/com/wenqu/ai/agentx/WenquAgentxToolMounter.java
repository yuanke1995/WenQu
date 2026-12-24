package com.wenqu.ai.agentx;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import com.wenqu.ai.agent.tool.ToolFamily;
import com.wenqu.ai.agent.tool.ToolFamilyProvider;
import com.wenqu.ai.agent.tool.ToolMountContext;
import com.wenqu.ai.agent.tool.ToolRegistry;
import lombok.RequiredArgsConstructor;

/**
 * 把工具族 provider 的回调包装成本轮工具持有对象，并生成调用期落点。
 */
@Component
@RequiredArgsConstructor
class WenquAgentxToolMounter {

    private final ToolRegistry toolRegistry;
    private final WenquAgentxBindings bindings;
    private final WenquAgentxToolContextProvider contextProvider;

    /** 一个工具族的挂载入参。 */
    record MountSpec(ToolFamilyProvider provider, ToolMountContext mc, List<Object> holders,
                     ChatCommand cmd, AgentxTurnSlot slot, List<ToolCallback> rawCallbacks,
                     Set<String> mcpToolNames, ExecutionPolicy policy, boolean approvalCanAsk,
                     String grantScope, Function<String, Map<String, Object>> enrichment) {
    }

    void mountFrom(MountSpec spec) {
        ToolFamilyProvider provider = spec.provider();
        ToolMountContext mc = spec.mc();
        List<Object> holders = spec.holders();
        AgentxTurnSlot slot = spec.slot();
        List<ToolCallback> rawCallbacks = spec.rawCallbacks();
        Set<String> mcpToolNames = spec.mcpToolNames();
        ExecutionPolicy policy = spec.policy();
        boolean approvalCanAsk = spec.approvalCanAsk();
        String grantScope = spec.grantScope();
        Function<String, Map<String, Object>> enrichment = spec.enrichment();
        for (ToolCallback cb : provider.callbacks(mc)) {
            String name = cb.getToolDefinition().name();
            if (AskUserTool.NAME.equals(name)) {
                continue;// 由框架原生 AskUserTool 顶替
            }
            // SSH 远端命令不进 run_code 的子调用清单：脚本不能绕过审批把远端命令当子调用打出去。
            if (provider.family() != ToolFamily.SSH) {
                rawCallbacks.add(cb);
            }
            if (provider.family() == ToolFamily.MCP) {
                mcpToolNames.add(name);
            }
            // 要不要问人沿用问渠的登记（未登记一律要审批，fail-closed）——不在框架侧另判一次「像不像写操作」。
            // 唯一豁免：游客轮里发布者授权名单内的 MCP 工具按「发布者预批」处理——分享页没有审批卡
            // 通道（approvalCanAsk=false），不豁免的话名单挂上了也一把调不动，逐个 deny 白烧步数。
            // 名单外的一切照旧：装配期根本不会挂，这里也拦不到。
            // 「要不要问人」里的档位那一半必须按调用现读：用户中途切档后下一次工具调用就按新档位判。
            // 登记性质与游客预批不随轮变，在建实例时算好一次即可。
            boolean registeredNeedsApproval = toolRegistry.requiresApproval(name) && !mc.guestPreapproved(name);
            BooleanSupplier needsApproval = () -> registeredNeedsApproval
                    && AgentxApprovalRules.asksHuman(policyOf(slot, policy));
            // 只读标记同样只问登记处那一份等级（读类/纯计算=只读）。未登记的名字按非只读处理，
            // 与上面那条审批口径一致：宁可少给，不给「平台不知道它会干什么」的工具放行。
            boolean readOnly = toolRegistry.find(name)
                    .map(com.wenqu.ai.agent.tool.ToolDescriptor::readOnly).orElse(false);
            // 上下文在<b>每次调用</b>时现建：槽位里是本轮最新的 pool/channel/hooks。
            // 闭包只捕获会话级的 slot 与这个工具名，不捕获任何一轮对象。
            holders.add(new SpringAiToolAdapter(cb, readOnly,
                    () -> withBaseContext(slot.require(), enrichment.apply(name)),
                    () -> policyOf(slot, policy),
                    needsApproval, approvalCanAsk,
                    // MCP、沙盒脚本与 SSH 远端输出都是外部数据：统一加信封并标脏本轮（见适配器字段注释）。
                    // 检索/联网/文档几族的信封在各自工具内，不在这里重复。
                    provider.family() == ToolFamily.MCP
                            || provider.family() == ToolFamily.SANDBOX
                            || provider.family() == ToolFamily.SSH,
                    () -> {
                        AgentxTurnSlot.Turn t = slot.current();
                        return t == null ? null : t.taint();
                    },
                    () -> bindings.toolGranted(grantScope, name)));
        }
    }

    /**
     * 把「裸 @Tool holder」包成 {@link SpringAiToolAdapter} 再放进 holders。
     */
    public void mountRawHolders(List<Object> holders, ExecutionPolicy policy,
                                boolean approvalCanAsk, AgentxTurnSlot slot, Object... rawHolders) {
        for (Object h : rawHolders) {
            if (h == null) {
                continue;
            }
            for (ToolCallback cb : org.springframework.ai.support.ToolCallbacks.from(h)) {
                String name = cb.getToolDefinition().name();
                boolean readOnly = toolRegistry.find(name)
                        .map(com.wenqu.ai.agent.tool.ToolDescriptor::readOnly).orElse(false);
                holders.add(new SpringAiToolAdapter(cb, readOnly,
                        () -> withBaseContext(slot.require(), Map.of()),
                        () -> policyOf(slot, policy),
                        false, approvalCanAsk, false,
                        () -> {
                            AgentxTurnSlot.Turn t = slot.current();
                            return t == null ? null : t.taint();
                        },
                        () -> false));
            }
        }
    }

    /** 沙盒工具的本轮落点（实现见 {@link AgentxToolContexts#sandboxContext}）。 */
    Map<String, Object> sandboxContext(String toolName, AgentxTurnSlot.Turn t) {
        return contextProvider.toolContexts().sandboxContext(toolName, t);
    }

    /** 每次调用都带上的基础落点（实现见 {@link AgentxToolContexts#withBaseContext}）。 */
    Map<String, Object> withBaseContext(AgentxTurnSlot.Turn t, Map<String, Object> perFamily) {
        return contextProvider.toolContexts().withBaseContext(t, perFamily);
    }

    /** 调用期的档位：优先当轮那份（管理员中途改审批档也能立刻生效），轮间空档才回落到建实例那份。 */
    private static ExecutionPolicy policyOf(AgentxTurnSlot slot, ExecutionPolicy fallback) {
        AgentxTurnSlot.Turn t = slot.current();
        return t == null ? fallback : t.policy();
    }
}
