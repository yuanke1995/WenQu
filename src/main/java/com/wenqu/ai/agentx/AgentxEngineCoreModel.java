package com.wenqu.ai.agentx;

import org.springframework.stereotype.Component;
import com.wenqu.ai.agentx.turn.TurnPromptAssembler;

/**
 * 框架引擎模型/用量/轮快照核心：提示词装配、模型配置、用量、计划卡快照、轮快照、轮支持、落库与收尾器、录制工厂。
 * <p>从 {@code AgentscopeChatEngine} 构造器拆出，收敛单类耦合。
 */
@Component
public class AgentxEngineCoreModel {

    private final AgentxEngineDepsA depsA;
    private final AgentxEngineDepsB depsB;
    private final AgentxEngineDepsC depsC;
    private final AgentxEngineState state;

    private final TurnPromptAssembler promptAssembler;
    private final AgentxModelConfig modelConfig;
    private final AgentxTurnUsage turnUsage;
    private final AgentxPlanCardSnapshot planCardSnapshot;
    private final AgentxTurnSnapshot turnSnapshotBuilder;
    private final AgentxTurnSupport turnSupport;
    private final AgentxTurnPersister turnPersister;
    private final AgentxTurnFinisher finisher;
    private final AgentxTurnRecordingFactory recordingFactory;

    public AgentxEngineCoreModel(AgentxEngineDepsA depsA, AgentxEngineDepsB depsB, AgentxEngineDepsC depsC,
                                 AgentxEngineCoreShared shared, AgentxEngineState state,
                                 AgentxTurnDefaults defaults) {
        this.depsA = depsA;
        this.depsB = depsB;
        this.depsC = depsC;
        this.state = state;
        this.promptAssembler = new TurnPromptAssembler(depsA.attachments(), depsB.skillRepository(),
                depsC.knowledgeMapper(), depsC.documentMapper());
        this.modelConfig = new AgentxModelConfig(depsA.modelRegistry(), depsA.configService(),
                depsA.sessions(), depsC.usageLedger(), depsB.orgService());
        this.turnUsage = new AgentxTurnUsage(depsA.keywordExtractor());
        this.planCardSnapshot = new AgentxPlanCardSnapshot(depsA.sessions(), depsA.configService());
        this.turnSnapshotBuilder = new AgentxTurnSnapshot(shared.agentBinding(), depsA.artifactService(),
                planCardSnapshot);
        this.turnSupport = new AgentxTurnSupport(depsA.attachments(), depsA.sessionService(),
                depsA.sessions(), depsA.tools(), depsB.skillStatsStore(), depsA.configService());
        this.turnPersister = new AgentxTurnPersister(depsB.turnChangeService(), turnUsage, shared.persister(),
                depsA.artifactService(), depsC.goalService(), shared.agentBinding(),
                depsC.agentWebhookService(), depsA.sessions(), depsA.sessionService(), depsA.tools(),
                state::memberLiveFeed);
        this.finisher = new AgentxTurnFinisher(depsB.turnChangeService(), depsB.citations(), turnUsage,
                depsC.goalService(), shared.agentBinding(), depsA.sessions(), turnPersister,
                depsC.sessionLiveHub());
        this.recordingFactory = new AgentxTurnRecordingFactory(depsA.tools(), shared.displayNames(),
                defaults::bindFrameworkToolGate);
    }

    TurnPromptAssembler promptAssembler() { return promptAssembler; }

    AgentxModelConfig modelConfig() { return modelConfig; }

    AgentxTurnUsage turnUsage() { return turnUsage; }

    AgentxPlanCardSnapshot planCardSnapshot() { return planCardSnapshot; }

    AgentxTurnSnapshot turnSnapshotBuilder() { return turnSnapshotBuilder; }

    AgentxTurnSupport turnSupport() { return turnSupport; }

    AgentxTurnPersister turnPersister() { return turnPersister; }

    AgentxTurnFinisher finisher() { return finisher; }

    AgentxTurnRecordingFactory recordingFactory() { return recordingFactory; }

    AgentxEngineState state() { return state; }

    AgentxEngineDepsA depsA() { return depsA; }

    AgentxEngineDepsB depsB() { return depsB; }

    AgentxEngineDepsC depsC() { return depsC; }
}
