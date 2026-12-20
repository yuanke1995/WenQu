package com.wenqu.ai.service.workflowapi;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.WorkflowApprovalRequest;
import com.wenqu.ai.dto.WorkflowAutomationRequest;
import com.wenqu.ai.dto.WorkflowBatchRequest;
import com.wenqu.ai.dto.WorkflowPublishRequest;
import com.wenqu.ai.dto.WorkflowRunRequest;
import com.wenqu.ai.dto.WorkflowSaveRequest;
import com.wenqu.ai.dto.WorkflowValidateRequest;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.service.WorkflowService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;

/** 工作流管理接口编排：请求解包与统一响应。 */
@Service
@RequiredArgsConstructor
public class WorkflowWebService {

    private final WorkflowService workflowService;

    public ResultJson list() {
        return ResultJson.ok(workflowService.listVisible());
    }

    public ResultJson configDefaults() {
        return ResultJson.ok(workflowService.configDefaults());
    }

    public ResultJson get(String id) {
        return ResultJson.ok(workflowService.getVisible(id));
    }

    public ResultJson create(WorkflowSaveRequest body) {
        Workflow row = workflowService.create(str(body == null ? null : body.getName()),
                str(body == null ? null : body.getDescription()),
                str(body == null ? null : body.getDsl()),
                str(body == null ? null : body.getProjectId()));
        return ResultJson.ok(Map.of("id", row.getId(), "name", row.getName()));
    }

    public ResultJson export(String id) {
        Workflow row = workflowService.requireManage(id);
        return ResultJson.ok(Map.of(
                "name", row.getName(),
                "description", row.getDescription() == null ? "" : row.getDescription(),
                "dsl", row.getDsl() == null ? "" : row.getDsl()));
    }

    public ResultJson importDsl(WorkflowSaveRequest body) {
        String dsl = str(body == null ? null : body.getDsl());
        String name = str(body == null ? null : body.getName());
        if (name == null || name.isBlank()) name = "导入的工作流";
        Workflow row = workflowService.create(name, str(body == null ? null : body.getDescription()), dsl);
        return ResultJson.ok(Map.of("id", row.getId(), "name", row.getName()), "已导入");
    }

    public ResultJson update(String id, WorkflowSaveRequest body) {
        Workflow row = workflowService.update(id, str(body == null ? null : body.getName()),
                str(body == null ? null : body.getDescription()),
                str(body == null ? null : body.getDsl()),
                str(body == null ? null : body.getProjectId()));
        return ResultJson.ok(Map.of("id", row.getId(), "name", row.getName()));
    }

    public ResultJson delete(String id) {
        workflowService.delete(id);
        return ResultJson.ok(Map.of("id", id));
    }

    public ResultJson batchDelete(WorkflowBatchRequest body) {
        return ResultJson.ok(workflowService.batchDelete(ids(body == null ? null : body.getIds())));
    }

    public ResultJson batchPublish(WorkflowBatchRequest body) {
        return ResultJson.ok(workflowService.batchPublish(ids(body == null ? null : body.getIds()),
                str(body == null ? null : body.getNote())));
    }

    public ResultJson batchUnpublish(WorkflowBatchRequest body) {
        return ResultJson.ok(workflowService.batchUnpublish(ids(body == null ? null : body.getIds())));
    }

    public ResultJson publish(String id, WorkflowPublishRequest body) {
        return ResultJson.ok(workflowService.publish(id, str(body == null ? null : body.getNote())));
    }

    public ResultJson unpublish(String id) {
        return ResultJson.ok(workflowService.unpublish(id));
    }

    public ResultJson versions(String id) {
        return ResultJson.ok(workflowService.listVersions(id));
    }

    public ResultJson rollback(String id, int version) {
        return ResultJson.ok(workflowService.rollback(id, version));
    }

    public ResultJson validate(WorkflowValidateRequest body) {
        return ResultJson.ok(workflowService.validate(str(body == null ? null : body.getDsl())));
    }

    public ResultJson run(String id, WorkflowRunRequest body) {
        Map<String, Object> inputs = inputsOf(body == null ? null : body.getInputs());
        boolean async = body != null && Boolean.TRUE.equals(body.getAsync());
        return ResultJson.ok(async ? workflowService.runAsync(id, inputs) : workflowService.run(id, inputs));
    }

    public SseEmitter runStream(String id, String runId) {
        return workflowService.subscribeRunStream(id, runId);
    }

    public ResultJson cancelRun(String id, String runId) {
        return ResultJson.ok(workflowService.cancelQueuedRun(id, runId));
    }

    public ResultJson runList(String id) {
        return ResultJson.ok(workflowService.listRuns(id));
    }

    public ResultJson runDetail(String id, String runId) {
        return ResultJson.ok(workflowService.getRun(id, runId));
    }

    public ResultJson pendingApproval(String id, String runId) {
        return ResultJson.ok(workflowService.pendingApproval(id, runId));
    }

    public ResultJson resolveApproval(String id, String runId, WorkflowApprovalRequest body) {
        boolean approved = body != null && Boolean.TRUE.equals(body.getApproved());
        return ResultJson.ok(workflowService.approveRun(id, runId, approved));
    }

    public ResultJson templates() {
        return ResultJson.ok(workflowService.templates());
    }

    public ResultJson fromAgent(String agentId) {
        Workflow row = workflowService.createFromAgent(agentId);
        return ResultJson.ok(Map.of("id", row.getId(), "name", row.getName()));
    }

    public ResultJson resume(String id, String runId) {
        return ResultJson.ok(workflowService.resumeRun(id, runId));
    }

    public ResultJson automation(String id) {
        return ResultJson.ok(workflowService.automationConfig(id));
    }

    public ResultJson saveAutomation(String id, WorkflowAutomationRequest body) {
        return ResultJson.ok(workflowService.saveAutomation(id, body == null ? null : body.toMap()));
    }

    public ResultJson runScheduleNow(String id) {
        return ResultJson.ok(workflowService.runScheduleNow(id));
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static List<String> ids(Object v) {
        if (!(v instanceof List<?> list)) return List.of();
        return list.stream().map(String::valueOf).toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> inputsOf(Object v) {
        return v instanceof Map ? (Map<String, Object>) v : Map.of();
    }
}
