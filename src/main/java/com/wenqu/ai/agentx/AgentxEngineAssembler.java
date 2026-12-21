package com.wenqu.ai.agentx;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 按装配顺序构造 {@link AgentscopeChatEngine}：依赖由三组持有类提供，本类只负责组装。
 */
@Component
@RequiredArgsConstructor
public class AgentxEngineAssembler {

    private final AgentxEngineDepsA depsA;
    private final AgentxEngineDepsB depsB;
    private final AgentxEngineDepsC depsC;

    public AgentscopeChatEngine build() {
        return new AgentscopeChatEngine(
                depsA.modelRegistry(), depsA.configService(), depsA.properties(), depsA.tools(),
                depsA.sessions(), depsA.sessionService(), depsA.teamService(), depsA.attachments(),
                depsA.userImages(), depsA.keywordExtractor(), depsA.artifactService(), depsA.sandboxService(),
                depsB.consultService(), depsB.citations(), depsB.redisProperties(), depsB.qaLog(),
                depsB.toolRegistry(), depsB.projectService(), depsB.projectFileService(),
                depsB.turnChangeService(), depsB.skillRepository(), depsB.skillStatsStore(),
                depsB.orgService(), depsB.userConfigService(), depsC.usageLedger(),
                depsC.goalService(), depsC.turnNotify(), depsC.agentWebhookService(),
                depsC.chatRunBus(), depsC.mcpToolLabelService(),
                depsC.journalRotation(), depsC.knowledgeMapper(), depsC.documentMapper(),
                depsC.chatService()::resolveTurnModel);
    }
}
