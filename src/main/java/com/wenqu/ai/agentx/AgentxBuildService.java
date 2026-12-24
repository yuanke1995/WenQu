package com.wenqu.ai.agentx;

import java.util.List;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.permission.SandboxMode;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.workspace.EffectiveWorkspace;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;

/**
 * 框架引擎建实例协作者：组装 HarnessAgent 构建参数并收尾（文件系统、本机执行器环境与工作区根）。
 * <p>从 {@code AgentscopeChatEngine} 的 buildAgent 拆出，收敛单类耦合。
 */
@Component
public class AgentxBuildService {

    private final AgentxBuildCore core;
    private final AgentxWorkspaceSupport workspace;
    private final AgentxTurnDefaults defaults;
    private final AgentxEngineState state;
    private final ConfigService configService;

    public AgentxBuildService(AgentxBuildCore core, AgentxWorkspaceSupport workspace,
                              AgentxTurnDefaults defaults, AgentxEngineState state,
                              ConfigService configService) {
        this.core = core;
        this.workspace = workspace;
        this.defaults = defaults;
        this.state = state;
        this.configService = configService;
    }

    HarnessAgent buildAgent(AgentxSessionOpener.BuildSpec spec) {
        ChatCommand cmd = spec.cmd();
        var policy = spec.policy();
        var route = spec.route();
        var hooks = spec.hooks();
        var binding = spec.binding();
        var slot = spec.slot();
        boolean sandboxEnabled = spec.sandboxEnabled();
        var ew = spec.ew();
        var scaffold = core.agentScaffold().build(new AgentxAgentScaffold.BuildSpec(
                cmd, policy, slot, sandboxEnabled, configService.get("chat.agentscopeStateDir"),
                () -> defaults.teamActive(cmd), state.teamGateway()));
        var prep = core.buildPrep().prepare(new AgentxBuildPrep.PrepareSpec(
                cmd, policy, route, binding, hooks, slot));
        // 本轮的沙盒/工作区文件系统：build 期算一次，既喂给 builder 的 abstractFilesystem，
        // 也给读图工具（read_image）复用同一份——两处若各算一次，可能拿到不同后端、读写与读图指向不同盘。
        var frameworkFs = workspace.frameworkFilesystem(cmd,
                policy.sandboxMode() == SandboxMode.DANGER_FULL_ACCESS, sandboxEnabled, ew);
        var agentBuilder = core.agentBuilderFactory().builder(new AgentxBuildInput(
                cmd, policy, route, hooks, binding, slot, scaffold.stateDir(), scaffold.toolkit(),
                prep.chatModel(), prep.auxModel(), prep.subagentTargets(), prep.stepBudget(), prep.repeatGuard(),
                prep.toolGate(), frameworkFs, prep.workspaceMemory(), prep.userMemoryReadonly(),
                workspace.localExecutorEnvironment(cmd, ew), workspace.promptCtx().teamGuidance(cmd)));
        return core.agentFinalize().finalize(new AgentxAgentFinalize.Input(agentBuilder, cmd, route, binding, hooks,
                slot, prep.auxModel(), frameworkFs, prep.subagentTargets(), defaults.teamActive(cmd),
                state.teamBus(), state.teamGateway(), ew));
    }

    /** ew 非空时用建实例那轮的解析结果决定文件系统；null=旁路现查。 */
    AbstractFilesystem frameworkFilesystem(ChatCommand cmd, boolean unrestrictedWrites,
                                           boolean sandboxEnabled, EffectiveWorkspace ew) {
        return workspace.frameworkFilesystem(cmd, unrestrictedWrites, sandboxEnabled, ew);
    }

    /** ew 非空时用建实例那轮的解析结果（build 期消费者）；null=运行期现查。 */
    String localExecutorEnvironment(ChatCommand cmd, EffectiveWorkspace ew) {
        return workspace.localExecutorEnvironment(cmd, ew);
    }

    /** 工作区根的绝对路径（用于「越界写」的词法判断）。 */
    List<String> workspaceRootsOf(ChatCommand cmd, EffectiveWorkspace ew) {
        return workspace.workspaceRootsOf(cmd, ew);
    }

    /** 本轮工具卡记录器绑到框架工具档位闸（供录制工厂回调）。 */
    void bindFrameworkToolGate(ChatCommand cmd, AgentxTurnRecording recording) {
        defaults.bindFrameworkToolGate(cmd, recording);
    }
}
