package com.wenqu.ai.service.workflow;

import com.wenqu.ai.mapper.WorkflowMapper;
import com.wenqu.ai.mapper.WorkflowVersionMapper;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.vo.workflow.WorkflowPublishVo;
import com.wenqu.ai.vo.workflow.WorkflowRollbackVo;
import com.wenqu.ai.vo.workflow.WorkflowUnpublishVo;
import com.wenqu.ai.vo.workflow.WorkflowVersionVo;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 发布与版本历史门面（从 {@link WorkflowService} 抽出）：
 * 包装 {@link WorkflowVersionService} 并持有其宿主出口。
 */
@Component
final class WorkflowVersionFacade {

    private final WorkflowVersionService service;
    private final WorkflowVersionService.Host host;

    WorkflowVersionFacade(WorkflowMapper workflowMapper, WorkflowVersionMapper versionMapper,
                          WorkflowValidator validator, WorkflowQueryFacade queryFacade,
                          WorkflowRunAssembler assembler) {
        this.service = new WorkflowVersionService(versionMapper);
        this.host = new WorkflowVersionService.Host() {
            @Override
            public WorkflowMapper workflowMapper() {
                return workflowMapper;
            }

            @Override
            public WorkflowValidator validator() {
                return validator;
            }

            @Override
            public Workflow requireManage(String id) {
                return queryFacade.requireManage(id);
            }

            @Override
            public Workflow requireRead(String id) {
                return queryFacade.requireRead(id);
            }

            @Override
            public WorkflowDsl parseDsl(String dslText) {
                return assembler.parseDsl(dslText);
            }

            @Override
            public void assertCompilable(WorkflowDsl dsl) {
                assembler.assertCompilable(dsl);
            }
        };
    }

    WorkflowPublishVo publish(String id, String note) {
        return service.publish(host, id, note);
    }

    WorkflowUnpublishVo unpublish(String id) {
        return service.unpublish(host, id);
    }

    List<WorkflowVersionVo> listVersions(String id) {
        return service.listVersions(host, id);
    }

    WorkflowRollbackVo rollback(String id, int targetVersion) {
        return service.rollback(host, id, targetVersion);
    }
}
