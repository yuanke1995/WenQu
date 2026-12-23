package com.wenqu.ai.agentx;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import com.wenqu.ai.agent.tool.ToolRegistry;
import com.wenqu.ai.service.agents.ToolAssemblyService;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.tools.ToolsConfig;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 工具面裁剪与分组注册：ToolsConfig、组激活集与注册建组。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class WenquAgentxToolSurfaceService {

    private final ToolAssemblyService toolAssembly;
    private final ToolRegistry toolRegistry;
    private final WenquAgentxPolicyService policyService;

    /** 本刀纳入组管理的全部注册名（描述符名经别名换算）。 */
    public Set<String> groupableNames() {
        Set<String> out = new LinkedHashSet<>();
        for (var family : AgentxToolSurface.GROUPED_FAMILIES) {
            for (var d : toolRegistry.ofFamily(family)) {
                out.add(AgentxToolSurface.registeredName(d.name()));
            }
        }
        return out;
    }

    /**
     * 本轮交给框架的 {@code ToolsConfig}：由问渠业务判据算出「允许集合」，再交框架 {@code ToolFilter}
     * 做最终裁剪（schema/查找/执行一起消失）。
     */
    public ToolsConfig toolsConfig(ChatCommand cmd, ExecutionPolicy policy,
                                   Collection<String> registeredNames) {
        return AgentxToolSurface.toolsConfig(new AgentxToolSurface.ToolsConfigSpec(
                toolAssembly, toolRegistry, policyService.agentOf(cmd), cmd, policy, registeredNames));
    }

    /**
     * 按<b>老装配判据</b>算出本轮允许的注册名——这是组激活集的输入。
     */
    public Set<String> turnGroupedNames(ChatCommand cmd, ExecutionPolicy policy) {
        var mc = toolAssembly.mountContext(new ToolAssemblyService.MountRequest(
                policyService.agentOf(cmd), cmd.getUserId(), cmd.isGuestMode(),
                cmd.branchTurn(), cmd.getWfDepth(), (code, message) -> {
                }, policy, cmd.getGuestMcpServers(), AgentxTextUtil.canInteract(cmd),
                com.wenqu.ai.agent.tool.TurnProvenance.isDirectHuman(cmd) && !cmd.isPlanMode()));
        Set<String> out = new LinkedHashSet<>();
        for (var family : AgentxToolSurface.GROUPED_FAMILIES) {
            for (var d : toolRegistry.ofFamily(family)) {
                if (toolRegistry.exposes(family, d.name(), mc)) {
                    out.add(AgentxToolSurface.registeredName(d.name()));
                }
            }
        }
        return out;
    }

    /**
     * 注册工具持有对象，并给问渠工具<b>一把建一个 EXTERNAL 组</b>（组名=工具名）。
     *
     * @return 本轮真正建了组的注册名（每轮激活集只会在这份名单里增删）
     */
    public Set<String> registerWithGroups(Toolkit toolkit, List<Object> holders) {
        Set<String> before = new LinkedHashSet<>(toolkit.getToolNames());
        for (Object holder : holders) {
            try {
                toolkit.registerTool(holder);
            } catch (Exception t) {
                log.warn("[agentx] registerTool 失败 holder={}: {}", holder.getClass().getSimpleName(), t.toString());
            }
        }
        Set<String> added = new LinkedHashSet<>(toolkit.getToolNames());
        added.removeAll(before);
        log.debug("[agentx] 本轮注册新增工具 {} 个: {}", added.size(), added);
        Set<String> groupable = groupableNames();
        Set<String> grouped = new LinkedHashSet<>();
        for (String name : added) {
            if (!groupable.contains(name)) {
                continue;
            }
            if (toolkit.getToolGroup(name) == null) {
                toolkit.createToolGroup(name, "wenqu:" + name, true,
                        io.agentscope.core.tool.ToolGroupScope.EXTERNAL);
            }
            toolkit.addToolToGroup(name, name);
            grouped.add(name);
        }
        // 漏闸断言：属于本刀的族却没进组的注册名 = 无组 = 永远出现在模型工具表里，
        // 档位裁剪与按名白名单一概拦不住。宁可当场说错名字，也不要留着静默漏一道闸。
        for (String name : added) {
            if (grouped.contains(name)) {
                continue;
            }
            var family = toolRegistry.familyOf(name);
            if (family != null && AgentxToolSurface.GROUPED_FAMILIES.contains(family)) {
                log.error("[agentx] 工具 {} 属于族 {} 却没进组（登记名与注册名不同源？）："
                        + "它将永远出现在模型工具表里，档位与白名单拦不住", name, family.code());
            }
        }
        // 反向核对：名单里有、这轮却没注册进来的名字。族开关关着是正常态，所以只记 info；
        // 但它同时是「别名写错→建了一条空组、真工具无组」唯一的可见线索。
        for (String name : groupable) {
            if (!added.contains(name)) {
                log.info("[agentx] 组管理名单里的 {} 本轮未注册进 Toolkit（族开关关着、游客收窄，或别名与注册名不符）", name);
            }
        }
        return grouped;
    }
}
