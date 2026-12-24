package com.wenqu.ai.agentx;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.service.workspace.EffectiveWorkspace;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;
import lombok.extern.slf4j.Slf4j;

/**
 * 框架引擎工作区/文件系统支持协作者：prompt 上下文装配、工作区根解析、本机执行器环境说明与文件系统解析。
 * <p>从 {@code AgentscopeChatEngine} 拆出，收敛单类耦合与单方法复杂度。
 */
@Slf4j
@Component
public class AgentxWorkspaceSupport {

    private final AgentxEngineDepsA depsA;
    private final AgentxEngineDepsB depsB;
    private final AgentxTurnDefaults defaults;
    private final AgentxPromptContext promptCtx;
    private final AgentxFilesystemResolver fsResolver;

    public AgentxWorkspaceSupport(AgentxEngineDepsA depsA, AgentxEngineDepsB depsB,
                                  AgentxTurnDefaults defaults) {
        this.depsA = depsA;
        this.depsB = depsB;
        this.defaults = defaults;
        this.promptCtx = new AgentxPromptContext(depsA.properties(), depsB.projectFileService(),
                depsB.projectService(), depsA.tools(), depsA.configService(), depsA.sessionService(),
                defaults::teamActive);
        this.fsResolver = new AgentxFilesystemResolver(depsA.sessions(), depsA.sandboxService(),
                depsB.projectService(), promptCtx);
    }

    AgentxPromptContext promptCtx() {
        return promptCtx;
    }

    /** ew 非空时用建实例那轮的解析结果决定文件系统（与实例键同源）；null=旁路现查。 */
    AbstractFilesystem frameworkFilesystem(ChatCommand cmd, boolean unrestrictedWrites, boolean sandboxEnabled,
                                           EffectiveWorkspace ew) {
        return fsResolver.resolve(cmd, unrestrictedWrites, sandboxEnabled, ew);
    }

    /** 本机执行器模式的真实执行环境说明。 */
    String localExecutorEnvironment(ChatCommand cmd) {
        return localExecutorEnvironment(cmd, null);
    }

    /** ew 非空时用建实例那轮的解析结果（build 期消费者）；null=运行期现查。 */
    String localExecutorEnvironment(ChatCommand cmd, EffectiveWorkspace ew) {
        if (ew != null) {
            if (ew.kind() != EffectiveWorkspace.Kind.IMPLICIT_LOCAL
                    && ew.kind() != EffectiveWorkspace.Kind.EXPLICIT_LOCAL
                    && ew.kind() != EffectiveWorkspace.Kind.EXPLICIT_SSH) { return ""; }
            String root = ew.primaryRoot();
            if (root == null || root.isBlank()){ return ""; }
            return AgentxTextUtil.localEnvText(root, ew.fallbackNotice());
        }
        var ws = depsA.sandboxService() == null ? null
                : depsA.sandboxService().sessionWorkspaceOf(cmd.getSessionId(), cmd.getUserId());
        if (ws == null || !ws.local()){ return ""; }
        String root = ws.rootPath();
        if (root == null || root.isBlank()){ return ""; }
        return AgentxTextUtil.localEnvText(root, ws.fallbackNotice());
    }

    /** 工作区根的绝对路径（用于「越界写」的词法判断）。 */
    List<String> workspaceRootsOf(ChatCommand cmd) {
        return workspaceRootsOf(cmd, null);
    }

    /**
     * @param ew 建实例那轮的解析结果（build 期消费者传）；null=运行期现查（审批卡等），
     *           两者口径一致：都取显式工作区的全部根、主根排第一。
     */
    List<String> workspaceRootsOf(ChatCommand cmd, EffectiveWorkspace ew) {
        List<String> out = new ArrayList<>();
        try {
            List<String> raw;
            if (ew != null && ew.explicit()) {
                raw = new ArrayList<>();
                if (ew.primaryRoot() != null){ raw.add(ew.primaryRoot()); }
                for (String p : ew.roots()) {
                    if (!p.equals(ew.primaryRoot())){
                        raw.add(p);
                    }
                }
            } else {
                var p = depsB.projectService().projectOfSession(cmd.getSessionId());
                if (p == null || !depsB.projectService().isDirect(p)){ return out; }
                var primary = depsB.projectService().primaryRootOf(p);
                raw = new ArrayList<>();
                // 主根必须排第一：相对路径（含 ..）按主根解析，AgentxDestructiveCommands 取 roots.get(0)
                if (primary != null && primary.getPath() != null && !primary.getPath().isBlank()) {
                    raw.add(primary.getPath());
                }
                for (var r : depsB.projectService().rootsOf(p)) {
                    if (r == null || r.getPath() == null || r.getPath().isBlank()){ continue; }
                    if (primary != null && r.getPath().equals(primary.getPath())){ continue; }
                    raw.add(r.getPath());
                }
            }
            for (String p : raw){ out.add(AgentxTextUtil.realRoot(p)); }
        } catch (Exception e) {
            log.warn("[agentx] 工作区根解析失败（越界写确认按无根处理）session={}: {}",
                    cmd.getSessionId(), e.getMessage());
        }
        return out;
    }
}
