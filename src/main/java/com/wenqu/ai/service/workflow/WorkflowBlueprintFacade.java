package com.wenqu.ai.service.workflow;

import org.springframework.stereotype.Component;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.service.agents.AgentService;

/**
 * 智能体委派编排转工作流门面（从 {@link WorkflowService} 抽出）：
 * 包装 {@link WorkflowAgentBlueprint} 并持有其宿主出口。
 */
@Component
final class WorkflowBlueprintFacade {

    private final WorkflowAgentBlueprint blueprint = new WorkflowAgentBlueprint();
    private final AgentService agentService;
    private final WorkflowCatalogFacade catalogFacade;

    WorkflowBlueprintFacade(AgentService agentService, WorkflowCatalogFacade catalogFacade) {
        this.agentService = agentService;
        this.catalogFacade = catalogFacade;
    }

    /** 把智能体的委派编排一键转成工作流（语义与可见性口径见 {@link WorkflowAgentBlueprint}）。 */
    Workflow createFromAgent(String agentId) {
        WorkflowAgentBlueprint.Host blueprintHost = new WorkflowAgentBlueprint.Host() {
            @Override
            public Agent resolveAgent(String id) {
                return agentService.resolveForTurn(id, null);
            }
        };
        return blueprint.fromAgent(blueprintHost, agentId,
                (name, description, dslText) -> catalogFacade.create(name, description, dslText, null));
    }
}
