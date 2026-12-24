package com.wenqu.ai.service.workflowapi;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.WorkflowApprovalRequest;
import com.wenqu.ai.dto.WorkflowAutomationRequest;
import com.wenqu.ai.dto.WorkflowBatchRequest;
import com.wenqu.ai.dto.WorkflowPublishRequest;
import com.wenqu.ai.dto.WorkflowRunRequest;
import com.wenqu.ai.dto.WorkflowSaveRequest;
import com.wenqu.ai.dto.WorkflowValidateRequest;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.vo.common.BatchResultVo;
import com.wenqu.ai.vo.workflow.WorkflowApprovalVo;
import com.wenqu.ai.vo.workflow.WorkflowAutomationVo;
import com.wenqu.ai.vo.workflow.WorkflowBriefVo;
import com.wenqu.ai.vo.workflow.WorkflowConfigDefaultsVo;
import com.wenqu.ai.vo.workflow.WorkflowExportVo;
import com.wenqu.ai.vo.workflow.WorkflowListVo;
import com.wenqu.ai.vo.workflow.WorkflowPublishVo;
import com.wenqu.ai.vo.workflow.WorkflowRollbackVo;
import com.wenqu.ai.vo.workflow.WorkflowRunVo;
import com.wenqu.ai.vo.workflow.WorkflowTemplateVo;
import com.wenqu.ai.vo.workflow.WorkflowUnpublishVo;
import com.wenqu.ai.vo.workflow.WorkflowValidateVo;
import com.wenqu.ai.vo.workflow.WorkflowVersionVo;
import com.wenqu.ai.vo.workflow.WorkflowVo;
import com.wenqu.ai.service.workflow.WorkflowService;
import lombok.RequiredArgsConstructor;

/** 工作流管理接口编排：请求解包与统一响应。 */
@Service
@RequiredArgsConstructor
public class WorkflowWebService {

    private final WorkflowService workflowService;

    public ResultJson<WorkflowListVo> list() {
        return ResultJson.ok(workflowService.listVisible());
    }

    public ResultJson<WorkflowConfigDefaultsVo> configDefaults() {
        return ResultJson.ok(workflowService.configDefaults());
    }

    public ResultJson<WorkflowVo> get(String id) {
        return ResultJson.ok(WorkflowVo.from(workflowService.getVisible(id)));
    }

    public ResultJson<WorkflowBriefVo> create(WorkflowSaveRequest body) {
        Workflow row = workflowService.create(str(body == null ? null : body.getName()),
                str(body == null ? null : body.getDescription()),
                str(body == null ? null : body.getDsl()),
                str(body == null ? null : body.getWorkspaceId()));
        return ResultJson.ok(new WorkflowBriefVo(row.getId(), row.getName()));
    }

    public ResultJson<WorkflowExportVo> export(String id) {
        Workflow row = workflowService.requireManage(id);
        return ResultJson.ok(new WorkflowExportVo(
                row.getName(),
                row.getDescription() == null ? "" : row.getDescription(),
                row.getDsl() == null ? "" : row.getDsl()));
    }

    public ResultJson<WorkflowBriefVo> importDsl(WorkflowSaveRequest body) {
        String dsl = str(body == null ? null : body.getDsl());
        String name = str(body == null ? null : body.getName());
        if (name == null || name.isBlank()){ name = "导入的工作流"; }
        Workflow row = workflowService.create(name, str(body == null ? null : body.getDescription()), dsl);
        return ResultJson.ok(new WorkflowBriefVo(row.getId(), row.getName()), "已导入");
    }

    public ResultJson<WorkflowBriefVo> update(String id, WorkflowSaveRequest body) {
        Workflow row = workflowService.update(id, str(body == null ? null : body.getName()),
                str(body == null ? null : body.getDescription()),
                str(body == null ? null : body.getDsl()),
                str(body == null ? null : body.getWorkspaceId()));
        return ResultJson.ok(new WorkflowBriefVo(row.getId(), row.getName()));
    }

    public ResultJson<WorkflowBriefVo> delete(String id) {
        workflowService.delete(id);
        return ResultJson.ok(new WorkflowBriefVo(id, null));
    }

    public ResultJson<BatchResultVo> batchDelete(WorkflowBatchRequest body) {
        return ResultJson.ok(workflowService.batchDelete(ids(body == null ? null : body.getIds())));
    }

    public ResultJson<BatchResultVo> batchPublish(WorkflowBatchRequest body) {
        return ResultJson.ok(workflowService.batchPublish(ids(body == null ? null : body.getIds()),
                str(body == null ? null : body.getNote())));
    }

    public ResultJson<BatchResultVo> batchUnpublish(WorkflowBatchRequest body) {
        return ResultJson.ok(workflowService.batchUnpublish(ids(body == null ? null : body.getIds())));
    }

    public ResultJson<WorkflowPublishVo> publish(String id, WorkflowPublishRequest body) {
        return ResultJson.ok(workflowService.publish(id, str(body == null ? null : body.getNote())));
    }

    public ResultJson<WorkflowUnpublishVo> unpublish(String id) {
        return ResultJson.ok(workflowService.unpublish(id));
    }

    public ResultJson<List<WorkflowVersionVo>> versions(String id) {
        return ResultJson.ok(workflowService.listVersions(id));
    }

    public ResultJson<WorkflowRollbackVo> rollback(String id, int version) {
        return ResultJson.ok(workflowService.rollback(id, version));
    }

    public ResultJson<WorkflowValidateVo> validate(WorkflowValidateRequest body) {
        return ResultJson.ok(workflowService.validate(str(body == null ? null : body.getDsl())));
    }

    public ResultJson<WorkflowRunVo> run(String id, WorkflowRunRequest body) {
        Map<String, Object> inputs = inputsOf(body == null ? null : body.getInputs());
        boolean async = body != null && Boolean.TRUE.equals(body.getAsync());
        WorkflowRun run = async ? workflowService.runAsync(id, inputs) : workflowService.run(id, inputs);
        return ResultJson.ok(WorkflowRunVo.from(run));
    }

    public SseEmitter runStream(String id, String runId) {
        return workflowService.subscribeRunStream(id, runId);
    }

    public ResultJson<WorkflowRunVo> cancelRun(String id, String runId) {
        return ResultJson.ok(WorkflowRunVo.from(workflowService.cancelQueuedRun(id, runId)));
    }

    public ResultJson<List<WorkflowRunVo>> runList(String id) {
        return ResultJson.ok(workflowService.listRuns(id).stream().map(WorkflowRunVo::from).toList());
    }

    public ResultJson<WorkflowRunVo> runDetail(String id, String runId) {
        return ResultJson.ok(WorkflowRunVo.from(workflowService.getRun(id, runId)));
    }

    public ResultJson<WorkflowApprovalVo> pendingApproval(String id, String runId) {
        return ResultJson.ok(WorkflowApprovalVo.from(workflowService.pendingApproval(id, runId)));
    }

    public ResultJson<WorkflowRunVo> resolveApproval(String id, String runId, WorkflowApprovalRequest body) {
        boolean approved = body != null && Boolean.TRUE.equals(body.getApproved());
        return ResultJson.ok(WorkflowRunVo.from(workflowService.approveRun(id, runId, approved)));
    }

    public ResultJson<List<WorkflowTemplateVo>> templates() {
        return ResultJson.ok(workflowService.templates());
    }

    public ResultJson<WorkflowBriefVo> fromAgent(String agentId) {
        Workflow row = workflowService.createFromAgent(agentId);
        return ResultJson.ok(new WorkflowBriefVo(row.getId(), row.getName()));
    }

    public ResultJson<WorkflowRunVo> resume(String id, String runId) {
        return ResultJson.ok(WorkflowRunVo.from(workflowService.resumeRun(id, runId)));
    }

    public ResultJson<WorkflowAutomationVo> automation(String id) {
        return ResultJson.ok(workflowService.automationConfig(id));
    }

    public ResultJson<WorkflowAutomationVo> saveAutomation(String id, WorkflowAutomationRequest body) {
        return ResultJson.ok(workflowService.saveAutomation(id, body == null ? null : body.toMap()));
    }

    public ResultJson<WorkflowRunVo> runScheduleNow(String id) {
        return ResultJson.ok(WorkflowRunVo.from(workflowService.runScheduleNow(id)));
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static List<String> ids(Object v) {
        if (!(v instanceof List<?> list)){ return List.of(); }
        return list.stream().map(String::valueOf).toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> inputsOf(Object v) {
        return v instanceof Map ? (Map<String, Object>) v : Map.of();
    }
}
