package com.wenqu.ai.agentx;

import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.TurnPersister;
import com.wenqu.ai.agentx.turn.TurnSessionGateway;

/**
 * 框架引擎共享协作者核心：装配展示名/卡片/事件翻译/日志读取/沙盒意图/智能体绑定/待办收口与基础设施。
 * <p>从 {@code AgentscopeChatEngine} 构造器拆出，收敛单类耦合。
 */
@Component
public class AgentxEngineCoreShared {

    private final AgentxEngineDepsA depsA;
    private final AgentxEngineDepsB depsB;
    private final AgentxEngineDepsC depsC;
    private final AgentxEngineState state;
    private final AgentxWorkspaceSupport workspace;

    private final TurnPersister persister;
    private final ToolDisplayNames displayNames;
    private final AgentxToolCardBuilder toolCardBuilder;
    private final AgentxAskCard askCardBuilder;
    private final AgentxEventTranslator eventTranslator;
    private final AgentxLogDrain logDrain;
    private final AgentxSandboxIntent sandboxIntent;
    private final AgentxAgentBinding agentBinding;
    private final AgentxPendingAbandoner pendingAbandoner;
    private final AgentxPendingAnnouncer pendingAnnouncer;
    private final AgentxFrameworkInfra infra;
    private final TurnSessionGateway sessionGateway = new TurnSessionGateway();

    public AgentxEngineCoreShared(AgentxEngineDepsA depsA, AgentxEngineDepsB depsB, AgentxEngineDepsC depsC,
                                  AgentxEngineState state, AgentxWorkspaceSupport workspace) {
        this.depsA = depsA;
        this.depsB = depsB;
        this.depsC = depsC;
        this.state = state;
        this.workspace = workspace;
        this.persister = new TurnPersister(depsA.sessionService(), depsB.qaLog());
        this.displayNames = new ToolDisplayNames(depsB.toolRegistry(), depsC.mcpToolLabelService());
        this.toolCardBuilder = new AgentxToolCardBuilder(displayNames);
        this.askCardBuilder = new AgentxAskCard();
        this.eventTranslator = new AgentxEventTranslator(toolCardBuilder, depsB.skillStatsStore(),
                state::steerQueueHooks);
        this.logDrain = new AgentxLogDrain(eventTranslator);
        this.sandboxIntent = new AgentxSandboxIntent(depsA.sessions(), depsA.sandboxService(),
                depsB.projectService());
        this.agentBinding = new AgentxAgentBinding(depsA.tools(), depsB.orgService(),
                depsB.userConfigService(), depsA.modelRegistry());
        this.pendingAbandoner = new AgentxPendingAbandoner(depsA.sessions(), toolCardBuilder);
        this.pendingAnnouncer = new AgentxPendingAnnouncer(depsA.sessions(), askCardBuilder,
                depsA.configService(), displayNames, depsC.turnNotify(),
                workspace::workspaceRootsOf, depsC.agentWebhookService());
        this.infra = new AgentxFrameworkInfra(depsA.configService(), depsA.environment(), depsB.redisProperties());
    }

    TurnPersister persister() { return persister; }

    ToolDisplayNames displayNames() { return displayNames; }

    AgentxToolCardBuilder toolCardBuilder() { return toolCardBuilder; }

    AgentxAskCard askCardBuilder() { return askCardBuilder; }

    AgentxEventTranslator eventTranslator() { return eventTranslator; }

    AgentxLogDrain logDrain() { return logDrain; }

    AgentxSandboxIntent sandboxIntent() { return sandboxIntent; }

    AgentxAgentBinding agentBinding() { return agentBinding; }

    AgentxPendingAbandoner pendingAbandoner() { return pendingAbandoner; }

    AgentxPendingAnnouncer pendingAnnouncer() { return pendingAnnouncer; }

    AgentxFrameworkInfra infra() { return infra; }

    TurnSessionGateway sessionGateway() { return sessionGateway; }

    AgentxEngineState state() { return state; }

    AgentxEngineDepsA depsA() { return depsA; }

    AgentxEngineDepsB depsB() { return depsB; }

    AgentxEngineDepsC depsC() { return depsC; }

    /** 启动自检：框架会话状态存储的 Redis 必须在服务对外之前就位。 */
    void requireRedisForSessionState() {
        infra.stateStore();
    }
}
