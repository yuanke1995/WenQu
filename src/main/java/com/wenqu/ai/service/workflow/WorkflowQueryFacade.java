package com.wenqu.ai.service.workflow;

import org.springframework.stereotype.Component;
import com.wenqu.ai.mapper.WorkflowMapper;
import com.wenqu.ai.mapper.WorkflowRunMapper;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService;
import com.wenqu.ai.vo.workflow.WorkflowListVo;

/**
 * 工作流读取与可见性判定门面（从 {@link WorkflowService} 抽出）：
 * 包装 {@link WorkflowQueryService} 并持有其宿主出口。
 */
@Component
final class WorkflowQueryFacade {

    private final WorkflowQueryService service = new WorkflowQueryService();
    private final WorkflowQueryService.Host host;

    WorkflowQueryFacade(WorkflowMapper workflowMapper, WorkflowRunMapper runMapper,
                        ResourceVisibilityService visibility) {
        this.host = new WorkflowQueryService.Host() {
            @Override
            public WorkflowMapper workflowMapper() {
                return workflowMapper;
            }

            @Override
            public WorkflowRunMapper runMapper() {
                return runMapper;
            }

            @Override
            public ResourceVisibilityService visibility() {
                return visibility;
            }

            @Override
            public ResourceVisibilityService.Principal principal(WorkflowService.Principal p) {
                return new ResourceVisibilityService.Principal(p.uid(), p.departmentId(), p.role());
            }
        };
    }

    WorkflowListVo listVisible() {
        return service.listVisible(host, WorkflowService.Principal.current());
    }

    Workflow getVisible(String id) {
        return service.getVisible(host, id);
    }

    Workflow requireManage(String id) {
        return service.requireManage(host, id);
    }

    Workflow requireRead(String id) {
        return service.requireRead(host, id);
    }

    Workflow getOwnOrNull(String id) {
        return service.getOwnOrNull(host, id);
    }
}
