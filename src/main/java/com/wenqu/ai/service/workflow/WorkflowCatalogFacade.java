package com.wenqu.ai.service.workflow;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import com.wenqu.ai.mapper.WorkflowMapper;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.service.workspace.WorkspaceService;
import com.wenqu.ai.vo.common.BatchResultVo;
import com.wenqu.ai.vo.workflow.WorkflowConfigDefaultsVo;
import com.wenqu.ai.vo.workflow.WorkflowTemplateVo;
import com.wenqu.ai.vo.workflow.WorkflowValidateVo;

/**
 * 工作流目录（增删改/批量/校验/模板）门面（从 {@link WorkflowService} 抽出）：
 * 包装 {@link WorkflowCatalogService} 并持有其宿主出口。
 */
@Component
final class WorkflowCatalogFacade {

    private final WorkflowCatalogService service;
    private final WorkflowCatalogService.Host host;
    private final WorkflowRunAssembler assembler;

    WorkflowCatalogFacade(WorkflowMapper workflowMapper, WorkflowValidator validator,
                          WorkspaceService projectService, WorkflowQueryFacade queryFacade,
                          WorkflowVersionFacade versionFacade, WorkflowRunAssembler assembler) {
        this.service = new WorkflowCatalogService(projectService);
        this.assembler = assembler;
        this.host = new WorkflowCatalogService.Host() {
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
            public WorkflowDsl parseDsl(String dslText) {
                return assembler.parseDsl(dslText);
            }

            @Override
            public void assertCompilable(WorkflowDsl dsl) {
                assembler.assertCompilable(dsl);
            }

            @Override
            public String resolveWorkspaceId(String workspaceId) {
                return assembler.resolveWorkspaceId(workspaceId);
            }

            @Override
            public void publish(String id, String note) {
                versionFacade.publish(id, note);
            }

            @Override
            public void unpublish(String id) {
                versionFacade.unpublish(id);
            }
        };
    }

    Workflow create(String name, String description, String dslText, String workspaceId) {
        return service.create(host, name, description, dslText, workspaceId);
    }

    Workflow update(String id, String name, String description, String dslText, String workspaceId) {
        return service.update(host, id,
                new WorkflowCatalogService.UpdateCmd(name, description, dslText, workspaceId));
    }

    void delete(String id) {
        service.delete(host, id);
    }

    BatchResultVo batchDelete(List<String> ids) {
        return service.batchDelete(host, ids);
    }

    BatchResultVo batchPublish(List<String> ids, String note) {
        return service.batchPublish(host, ids, note);
    }

    BatchResultVo batchUnpublish(List<String> ids) {
        return service.batchUnpublish(host, ids);
    }

    WorkflowValidateVo validate(String dslText) {
        return service.validate(host, dslText);
    }

    /** 内置模板清单（见 {@link WorkflowTemplates}）：dsl 字段画布/创建接口直接可用 */
    List<WorkflowTemplateVo> templates() {
        List<WorkflowTemplateVo> out = new ArrayList<>();
        for (WorkflowTemplates.Template t : WorkflowTemplates.list()) {
            out.add(new WorkflowTemplateVo(t.key(), t.name(), t.description(), t.nodeCount(), t.dsl()));
        }
        return out;
    }

    WorkflowConfigDefaultsVo configDefaults() {
        return assembler.configDefaults();
    }
}
