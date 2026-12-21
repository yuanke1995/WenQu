package com.wenqu.ai.agentx;

import org.springframework.stereotype.Component;

/**
 * 框架引擎续跑核心：装配续跑上下文开启器（准备包 + 会话包 + 录制工厂 + 实例构建回调）。
 * <p>从 {@code AgentscopeChatEngine} 构造器拆出，收敛单类耦合。
 */
@Component
public class AgentxContinuationCore {

    private final AgentxContinuationOpener continuationOpener;

    public AgentxContinuationCore(AgentxEngineDepsA depsA, AgentxEngineDepsB depsB, AgentxEngineDepsC depsC,
                                  AgentxEngineCoreShared shared, AgentxEngineCoreModel modelCore,
                                  AgentxWorkspaceSupport workspace, AgentxBuildService buildService) {
        this.continuationOpener = new AgentxContinuationOpener(
                new AgentxContinuationPrep(depsA.sessions(), depsA.tools(), depsA.modelRegistry(),
                        new AgentxResumeCommand(workspace.promptCtx(), depsA.tools()),
                        shared.agentBinding(), shared.sandboxIntent(), depsC.chatService()::resolveTurnModel,
                        c2 -> depsA.sandboxService().resolveWorkspace(c2.getSessionId(), c2.getUserId(), true),
                        depsB.consultService()),
                new AgentxContinuationSession(depsA.sessions(), depsA.tools(), depsC.goalService(),
                        shared.sessionGateway()),
                modelCore.recordingFactory(), depsA.tools(), buildService::buildAgent);
    }

    AgentxContinuationOpener continuationOpener() {
        return continuationOpener;
    }
}
