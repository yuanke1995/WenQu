package com.wenqu.ai.agentx;

import org.springframework.stereotype.Component;

/**
 * 框架引擎建实例核心：工具护栏、实例脚手架、模型工厂、构建准备、AgentBuilder 与收尾器。
 * <p>从 {@code AgentscopeChatEngine} 构造器拆出，收敛单类耦合。
 */
@Component
public class AgentxBuildCore {

    private final AgentxToolGuard toolGuard;
    private final AgentxAgentScaffold agentScaffold;
    private final AgentxModelFactory modelFactory;
    private final AgentxBuildPrep buildPrep;
    private final AgentxAgentBuilder agentBuilderFactory;
    private final AgentxAgentFinalize agentFinalize;

    public AgentxBuildCore(AgentxEngineDepsA depsA, AgentxEngineDepsB depsB, AgentxEngineDepsC depsC,
                           AgentxEngineCoreShared shared, AgentxEngineCoreModel modelCore,
                           AgentxWorkspaceSupport workspace, AgentxTurnDefaults defaults,
                           AgentxLivePolicy livePolicy) {
        this.toolGuard = new AgentxToolGuard(depsA.tools(), depsA.modelRegistry());
        this.agentScaffold = new AgentxAgentScaffold(depsA.tools(), depsA.sessions(),
                depsC.goalService(), depsA.sessionService());
        this.modelFactory = new AgentxModelFactory(modelCore.modelConfig(), depsA.modelRegistry(),
                depsC.usageLedger(), depsA.sessions());
        this.buildPrep = new AgentxBuildPrep(depsA.sessions(), depsA.tools(), modelFactory,
                workspace.promptCtx(), shared.infra(), livePolicy);
        this.agentBuilderFactory = new AgentxAgentBuilder(modelCore.modelConfig(), shared.infra(), depsA.tools(),
                shared.agentBinding(), modelCore.turnSupport(), depsB.skillRepository(), depsA.artifactService(),
                workspace.promptCtx(), defaults::modelCallTimeoutSeconds, defaults::maxItersForTurn,
                new AgentxMiddlewareSet(),
                new AgentxModelWiring(modelCore.modelConfig(), defaults::modelCallTimeoutSeconds,
                        defaults::maxItersForTurn));
        this.agentFinalize = new AgentxAgentFinalize(
                new AgentxMemoryGate(modelCore.modelConfig(), depsB.projectService()),
                new AgentxTeamMode(), shared.infra(), depsA.tools(), shared.agentBinding(),
                new AgentxToolFinisher(toolGuard, workspace::workspaceRootsOf));
    }

    AgentxToolGuard toolGuard() { return toolGuard; }

    AgentxAgentScaffold agentScaffold() { return agentScaffold; }

    AgentxModelFactory modelFactory() { return modelFactory; }

    AgentxBuildPrep buildPrep() { return buildPrep; }

    AgentxAgentBuilder agentBuilderFactory() { return agentBuilderFactory; }

    AgentxAgentFinalize agentFinalize() { return agentFinalize; }
}
