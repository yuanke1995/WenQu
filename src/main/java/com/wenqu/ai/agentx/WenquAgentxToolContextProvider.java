package com.wenqu.ai.agentx;

import com.wenqu.ai.agent.runcode.RunCodeSubCallRuntime;
import com.wenqu.ai.service.session.SessionEventService;
import com.wenqu.ai.service.agents.TodoBridge;
import com.wenqu.ai.service.agents.TodoService;
import com.wenqu.ai.service.agents.ToolSpillService;
import org.springframework.stereotype.Component;

/**
 * 本轮工具落点袋（AgentxToolContexts）的装配持有者。
 */
@Component
class WenquAgentxToolContextProvider {

    private final AgentxToolContexts toolContexts;

    WenquAgentxToolContextProvider(ToolSpillService toolSpillService, RunCodeSubCallRuntime subCall,
                                   TodoService todoService, TodoBridge todoBridge,
                                   SessionEventService sessionEventService) {
        AgentxTodoWriter todoWriter = new AgentxTodoWriter(todoService, todoBridge, sessionEventService);
        this.toolContexts = new AgentxToolContexts(toolSpillService, subCall, todoWriter);
    }

    AgentxToolContexts toolContexts() {
        return toolContexts;
    }
}
