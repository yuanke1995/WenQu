package com.wenqu.ai.agentx;

import org.springframework.stereotype.Component;
import lombok.RequiredArgsConstructor;

/**
 * 按装配顺序构造 {@link AgentscopeChatEngine}：依赖由三组持有类提供，本类只负责组装。
 */
@Component
@RequiredArgsConstructor
public class AgentxEngineAssembler {

    private final AgentxEngineState state;
    private final AgentxEngineCoreShared shared;
    private final AgentxTurnDefaults defaults;
    private final AgentxChatFlowService chatFlow;
    private final AgentxFollowService followService;
    private final AgentxBuildService buildService;

    public AgentscopeChatEngine build() {
        return new AgentscopeChatEngine(state, shared, defaults, chatFlow, followService, buildService);
    }
}
