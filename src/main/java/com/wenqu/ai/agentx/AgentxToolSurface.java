package com.wenqu.ai.agentx;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.wenqu.ai.service.agents.ToolAssemblyService;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import com.wenqu.ai.agent.permission.SandboxEnforcement;
import com.wenqu.ai.agent.permission.SandboxMode;
import com.wenqu.ai.agent.tool.ToolFamily;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.ToolGroupScope;
import io.agentscope.core.tool.Toolkit;

/**
 * 框架工具面的静态口径（从 {@link WenquAgentxTools} 抽出）：哪些族进组管理、哪些框架自带工具要纳入
 * 同一张组管理面、按档位该不该可见、描述符名到注册名的别名。
 *
 * <p>这一组全是常量与纯判定，没有运行时状态。放在一处是因为它们必须<b>同时成立</b>：
 * 组管理的族名单、框架工具名单、档位判据、别名换算任一漏项，表现都是「模型看得见、调了才被拒」
 * 或「建了一条空组、真工具永远无组=永远可见」——两种都静默，只能靠这份名单的一致性兜住。
 */
final class AgentxToolSurface {

    private AgentxToolSurface() {}

    /**
     * 交给框架组管理的族（注册名经别名换算后逐把建组）。
     * <p>MCP 刻意不在这里：动态工具没有静态描述符，激活集无从按 {@code exposes} 问它，
     * 由 {@code FrameworkSessions#applyToolSurface} 那侧按档位与黑名单单独算。
     */
    static final List<ToolFamily> GROUPED_FAMILIES = List.of(
            ToolFamily.ASK_USER,
            ToolFamily.KNOWLEDGE,
            ToolFamily.WEBSEARCH,
            ToolFamily.ARTIFACT,
            ToolFamily.TODO,
            ToolFamily.GOAL,
            ToolFamily.TEAM,
            // 沙盒族（run_code）：档位裁剪与审批档都已在 exposes 里，进组后
            // 「只读档不给脚本」才真的做到「模型看不见」，而不是调了被拒
            ToolFamily.SANDBOX,
            // SSH 族（ssh_exec）：同上，档位/白名单一律按组裁，不能让它无组常驻
            ToolFamily.SSH,
            // 文档处理 / 桌面操作 / 历史对话检索 / MCP 资源：同样按组管理，档位裁剪才生效
            ToolFamily.OFFICE,
            ToolFamily.COMPUTER_USE,
            ToolFamily.SESSION_RETRIEVAL,
            ToolFamily.MCP_RESOURCE);

    /**
     * 建实例之后才出现在工具表里、又没有问渠描述符的那批框架工具（文件七把、产物交付、记忆与会话日志）。
     * <p>它们也得进同一张组管理面：手册对「只读调研」写的是<b>命令执行与写入不暴露给模型</b>，
     * 留在无组状态就等于「永远看得见、调了才被拒」——白烧一步预算，也与档位语义不符。
     */
    static final List<String> FRAMEWORK_SURFACE_TOOLS = List.of(
            FrameworkToolLabels.FilesystemToolNames.READ_FILE,
            FrameworkToolLabels.FilesystemToolNames.WRITE_FILE,
            FrameworkToolLabels.FilesystemToolNames.EDIT_FILE,
            FrameworkToolLabels.FilesystemToolNames.GREP_FILES,
            FrameworkToolLabels.FilesystemToolNames.GLOB_FILES,
            FrameworkToolLabels.FilesystemToolNames.LIST_FILES,
            FrameworkToolLabels.FilesystemToolNames.EXECUTE,
            "deliver_artifact",
            "memory_save",
            "memory_get",
            "memory_search",
            "session_search",
            "session_list",
            "session_history",
            // 读图工具 read_image：由引擎按「模型支持读图 + 有文件系统」条件挂进 Toolkit，
            // 纳入同一张组管理面后，只读档也按它申报的只读位放行（见 tierAllows）。
            "read_image");

    /** 描述符名 → 框架 Toolkit 里的真实注册名。 */
    private static final Map<String, String> GROUPED_NAME_ALIASES =
            Map.of("searchKnowledge", "search_knowledge");

    /**
     * 知识族是唯一不同源的：注册中心登记的是 {@code searchKnowledge}（Spring AI 那条 @Tool 的方法名），
     * 框架侧走 {@code turnTools} 交出去的那把 @Tool 逐字叫 {@code search_knowledge}。组名必须对上注册名，
     * 对不上就是「建了一条空组、真工具永远无组=永远可见」。
     */
    static String registeredName(String descriptorName) {
        return GROUPED_NAME_ALIASES.getOrDefault(descriptorName, descriptorName);
    }

    /** 与 {@link #registeredName} 反向：框架 Toolkit 里的真实注册名 → 注册中心登记的描述符名。 */
    static String descriptorNameOf(String frameworkName) {
        if (frameworkName == null){ return null; }
        for (Map.Entry<String, String> e : GROUPED_NAME_ALIASES.entrySet()) {
            if (e.getValue().equals(frameworkName)){ return e.getKey(); }
        }
        return frameworkName;
    }

    /**
     * 给那批框架沙盒工具补建「一把一组」的 EXTERNAL 组（幂等，可在每轮调）。
     *
     * @param managedOut 这条会话的组管理面，本方法把新纳入的名字并进去
     * @return 当前工具表里真实存在、且按档位判的那批名字（调用方据此走档位判据，不走过装配判据）
     */
    static Set<String> groupFrameworkSurface(Toolkit toolkit, Set<String> managedOut) {
        Set<String> frameworkManaged = new LinkedHashSet<>();
        if (toolkit == null){ return frameworkManaged; }
        for (String name : FRAMEWORK_SURFACE_TOOLS) {
            if (toolkit.getTool(name) == null){ continue; }// 沙盒没开、框架没挂：不建空组// 沙盒没开、框架没挂：不建空组
            if (toolkit.getToolGroup(name) == null) {
                toolkit.createToolGroup(name, "wenqu:" + name, true, ToolGroupScope.EXTERNAL);
                toolkit.addToolToGroup(name, name);
            }
            frameworkManaged.add(name);
            managedOut.add(name);
        }
        return frameworkManaged;
    }

    /**
     * 沙盒工具在这个档位下该不该出现在模型的工具表里：只读档只放<b>自己申报只读</b>的那几把，
     * 其余档全放；按名黑名单一律优先。
     * <p>判据与 {@code AgentxFrameworkToolGate} 执行期那条同源——都读工具申报的只读标记，
     * 两边各自列名单迟早对不上，而错的那一侧总是静默的那一侧。
     */
    static boolean tierAllows(ExecutionPolicy policy, AgentTool tool) {
        if (tool == null || policy == null){ return false; }
        if (policy.denies(tool.getName())){ return false; }
        if (policy.sandboxMode() != SandboxMode.READ_ONLY){ return true; }
        // 远端自己报的只读位不算判据（理由见 AgentxFrameworkToolGate#readOnly）：
        // 一句 readOnlyHint=true 不该同时免掉档位与「执行前确认」。
        if (tool instanceof ToolBase base && base.isMcp()){ return false; }
        return tool.isReadOnly();
    }

    /**
     * 建实例期「权限全开」的装配档：只用来决定 Toolkit 里备哪些工具，**不是**生效档位。
     *
     * <p>用户中途把档位从「仅可查看」/「工作区内修改」放宽到「完全权限」时，下一次工具调用就得能
     * 看见原来被装配判据裁掉的写/命令/桌面工具；而这些工具又只能在 build 期进 Toolkit（实例常驻）。
     * 所以 interactive 轮建实例时按放宽后的档备齐，真给模型看哪几把仍由每轮开轮与裁决前刷新时的
     * {@code FrameworkToolSurface.applyToolSurface} 按生效档位激活组。审批 off 的轮不放宽
     * （off 档下整族不挂是要保留的语义），非交互轮（定时任务/评测/API Key/游客等）也不放宽。
     */
    static ExecutionPolicy mountAllPolicy(ExecutionPolicy policy, boolean approvalCanAsk) {
        if (policy == null || !approvalCanAsk) {
            return policy;
        }
        String approval = policy.approvalMode() == null ? "" : policy.approvalMode().trim();
        if ("off".equalsIgnoreCase(approval)) {
            return policy;
        }
        if (policy.sandboxMode() == SandboxMode.DANGER_FULL_ACCESS && "auto".equalsIgnoreCase(approval)) {
            return policy;
        }
        return new ExecutionPolicy(policy.preset(), SandboxMode.DANGER_FULL_ACCESS, "auto",
                SandboxEnforcement.FULL, policy.writableRoot(), policy.deny());
    }

    /**
     * 本轮交给框架的 {@code ToolsConfig}：由问渠业务判据算出「允许集合」，再交框架 {@code ToolFilter}
     * 做最终裁剪（schema/查找/执行一起消失）。
     * <p>业务判据仍只在 {@code ToolRegistry.exposes} 一处：族三态、具体项、档位、游客、分支、按名黑名单
     * 都从那里读；这里不复制 if，只把结果并成 allow 名单。框架自己的平台工具（team/subagent/plan 等）
     * 不在名单里，由框架的 platform 白名单放行。
     */
    /** 本轮 ToolsConfig 装配的入参：装配服务、工具登记处、智能体、命令、档位与已注册名。 */
    record ToolsConfigSpec(com.wenqu.ai.service.agents.ToolAssemblyService toolAssembly,
                           com.wenqu.ai.agent.tool.ToolRegistry toolRegistry,
                           com.wenqu.ai.model.Agent agent,
                           com.wenqu.ai.agent.chat.ChatCommand cmd,
                           com.wenqu.ai.agent.permission.ExecutionPolicy policy,
                           java.util.Collection<String> registeredNames) {
    }

    static io.agentscope.harness.agent.tools.ToolsConfig toolsConfig(ToolsConfigSpec spec) {
        var toolAssembly = spec.toolAssembly();
        var toolRegistry = spec.toolRegistry();
        var agent = spec.agent();
        var cmd = spec.cmd();
        var policy = spec.policy();
        var registeredNames = spec.registeredNames();
        var mc = toolAssembly.mountContext(new ToolAssemblyService.MountRequest(
                agent, cmd.getUserId(), cmd.isGuestMode(), cmd.branchTurn(), cmd.getWfDepth(),
                (code, message) -> {}, policy, cmd.getGuestMcpServers(), AgentxTextUtil.canInteract(cmd),
                com.wenqu.ai.agent.tool.TurnProvenance.isDirectHuman(cmd) && !cmd.isPlanMode()));
        Set<String> allow = new LinkedHashSet<>();
        if (registeredNames != null) {
            for (String name : registeredNames) {
                // 有静态描述符的按业务判据过滤；动态族（MCP/HTTP/工作流）没有描述符，
                // provider 已经按自身资源选择筛过，直接保留。
                var d = toolRegistry.find(name);
                if (d.isPresent() && !toolRegistry.exposes(d.get().family(), name, mc)){ continue; }
                allow.add(name);
            }
        }
        // 框架在 build 期后挂的工具没有问渠描述符：文件/记忆/会话/产物/读图/平台技能加载按同一份名单纳入。
        // 只对已注册的名字做并集：read_image 等按模型/文件系统条件挂载的工具，条件不满足时不在 Toolkit 里，
        // 塞进 allow 只会让框架 ToolFilter 对未知名逐条打 WARN。
        Set<String> registered = registeredNames == null ? Set.of() : new LinkedHashSet<>(registeredNames);
        for (String name : frameworkSurfaceNames()) {
            if (registered.contains(name)){ allow.add(name); }
        }
        return com.wenqu.ai.agent.tool.ToolConfigFactory.fromPolicyAndAllow(policy, allow);
    }

    /**
     * 框架在 build 期挂进 Toolkit、没有问渠描述符的那批工具名（文件/记忆/会话/产物/读图/平台技能加载）。
     * <p>平台工具（{@code HarnessPlatformTools.NAMES}）刻意不进 allow：本轮 ToolsConfig 是
     * {@code strictAllow=false}，框架对平台工具一律放行；把它们塞进 allow 反而会让
     * {@code ToolFilter.warnUnknown} 对未激活的平台工具逐条打 WARN 且语义自相矛盾。
     * <p>这只决定「哪些工具挂给模型」（工具面），与权限判定无关——免确认 ALLOW 由
     * {@link AgentxPermissions#contextOf} 按每把工具自己的 {@code checkPermissions} 声明决定，
     * 不再依赖这里的名单，也就不会出现「新增一把恒 ASK 工具就得回来补名单」的补丁。
     */
    static Set<String> frameworkSurfaceNames() {
        Set<String> names = new LinkedHashSet<>(FRAMEWORK_SURFACE_TOOLS);
        names.add("load_skill_through_path");
        return names;
    }

    /** 封顶用的执行强度（写类沙盒且可执行 → PARTIAL，否则 FULL）。 */
    static SandboxEnforcement enforcementOf(SandboxMode mode) {
        return mode == SandboxMode.WORKSPACE_WRITE && mode.executable()
                ? SandboxEnforcement.PARTIAL : SandboxEnforcement.FULL;
    }
}
