package com.wenqu.ai.agentx;

import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.tools.ToolsConfig;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * WenquAgentxTools 公共 API 第三层：工具装配/分组与派遣助手。
 */
public abstract class WenquAgentxToolsApiC extends WenquAgentxToolsApiB {

    protected final WenquAgentxToolCatalog toolCatalog;
    protected final WenquAgentxToolSurfaceService surfaceService;
    protected final WenquAgentxSubagentService subagentService;

    protected WenquAgentxToolsApiC(WenquAgentxBindings bindings, WenquAgentxPolicyService policyService,
                                   WenquAgentxPoolFactory poolFactory, WenquAgentxTurnFactory turnFactory,
                                   WenquAgentxRunCodeService runCodeService,
                                   WenquAgentxCallerSupport callerSupport,
                                   WenquAgentxToolMounter mounter, WenquAgentxToolCatalog toolCatalog,
                                   WenquAgentxToolSurfaceService surfaceService,
                                   WenquAgentxSubagentService subagentService) {
        super(bindings, policyService, poolFactory, turnFactory, runCodeService, callerSupport, mounter);
        this.toolCatalog = toolCatalog;
        this.surfaceService = surfaceService;
        this.subagentService = subagentService;
    }

    /**
     * 框架引擎本轮工具装配的入参。
     *
     * @param onDegrade 降级出口（code, message），由引擎发成 warn 事件
     */
    public record FrameworkToolsSpec(ChatCommand cmd, ExecutionPolicy policy, AgentxTurnSlot slot,
                                     BiConsumer<String, String> onDegrade, boolean approvalCanAsk,
                                     boolean sandboxEnabled, boolean mcpEnabled) {
    }

    /**
     * 框架引擎本轮可用的工具持有对象。
     */
    public List<Object> frameworkTools(FrameworkToolsSpec spec) {
        return toolCatalog.frameworkTools(spec);
    }

    /**
     * 交给框架 Toolkit 的工具持有对象（框架反射收集 {@code @Tool}，schema 由框架生成）。
     */
    public List<Object> turnTools(ChatCommand cmd, AgentxTurnSlot slot) {
        return toolCatalog.turnTools(cmd, slot);
    }

    /** 档位名单覆盖的那几把框架沙盒工具名（系统巡检按它核「有没有漏建组=漏一道闸」）。 */
    public static List<String> frameworkSurfaceToolNames() {
        return AgentxToolSurface.FRAMEWORK_SURFACE_TOOLS;
    }

    /** 给框架沙盒工具补建「一把一组」的组（见 {@link AgentxToolSurface#groupFrameworkSurface}）。 */
    static Set<String> groupFrameworkSurface(Toolkit toolkit, Set<String> managedOut) {
        return AgentxToolSurface.groupFrameworkSurface(toolkit, managedOut);
    }

    /** 只读档可见性判据（见 {@link AgentxToolSurface#tierAllows}）。 */
    static boolean tierAllows(ExecutionPolicy policy, AgentTool tool) {
        return AgentxToolSurface.tierAllows(policy, tool);
    }

    /** 本刀纳入组管理的全部注册名（描述符名经别名换算）。 */
    public Set<String> groupableNames() {
        return surfaceService.groupableNames();
    }

    /**
     * 本轮交给框架的 {@code ToolsConfig}。
     */
    public ToolsConfig toolsConfig(ChatCommand cmd, ExecutionPolicy policy,
                                   Collection<String> registeredNames) {
        return surfaceService.toolsConfig(cmd, policy, registeredNames);
    }

    /**
     * 按<b>老装配判据</b>算出本轮允许的注册名——这是组激活集的输入。
     */
    public Set<String> turnGroupedNames(ChatCommand cmd, ExecutionPolicy policy) {
        return surfaceService.turnGroupedNames(cmd, policy);
    }

    /**
     * 注册工具持有对象，并给问渠工具<b>一把建一个 EXTERNAL 组</b>（组名=工具名）。
     *
     * @return 本轮真正建了组的注册名（每轮激活集只会在这份名单里增删）
     */
    public Set<String> registerWithGroups(Toolkit toolkit, List<Object> holders) {
        return surfaceService.registerWithGroups(toolkit, holders);
    }

    /**
     * 把「裸 @Tool holder」包成 {@link SpringAiToolAdapter} 再放进 holders。
     */
    public void mountRawHolders(List<Object> holders, ExecutionPolicy policy, boolean approvalCanAsk,
                                AgentxTurnSlot slot, Object... rawHolders) {
        mounter.mountRawHolders(holders, policy, approvalCanAsk, slot, rawHolders);
    }

    /**
     * 可派遣的助手。
     */
    public List<WenquAgentxTools.SubagentTarget> consultSubagentTargets(ChatCommand cmd, ExecutionPolicy policy,
                                                                        AgentxTurnSlot slot) {
        return subagentService.consultSubagentTargets(cmd, policy, slot);
    }

    /**
     * 派遣的两句纪律。
     */
    public String dispatchDiscipline() {
        return subagentService.dispatchDiscipline();
    }

    /**
     * @ 助手提及的强制咨询指令（用户在输入框点名「这一轮先问它」的那一位）。
     */
    public String agentMentionDirective(ChatCommand cmd, ExecutionPolicy policy) {
        return subagentService.agentMentionDirective(cmd, policy);
    }
}
