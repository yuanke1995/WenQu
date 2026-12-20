package com.wenqu.ai.service.workflowapi;

import com.wenqu.ai.config.SecurityConfig;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.WorkflowRunApiRequest;
import com.wenqu.ai.dto.WorkflowWebhookRequest;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.openapi.OpenApiScopes;
import com.wenqu.ai.service.ApiKeyService;
import com.wenqu.ai.service.WorkflowService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/** 对外工作流 API：Key scope 校验、inputs 解包与 run 公共视图拼装。 */
@Service
@RequiredArgsConstructor
public class WorkflowApiWebService {

    private final WorkflowService workflowService;
    private final ApiKeyService apiKeyService;

    public ResultJson run(String id, WorkflowRunApiRequest body, HttpServletRequest request) {
        Map<String, Object> inputs = inputsOf(body == null ? null : body.getInputs());
        Object keyId = request.getAttribute(SecurityConfig.ATTR_API_KEY_ID);
        String apiKeyId = keyId == null ? null : String.valueOf(keyId);
        apiKeyService.requireScope(apiKeyId, ApiKeyService.SCOPE_WORKFLOW_RUN);
        WorkflowRun run = workflowService.runByApi(id, inputs, apiKeyId);
        return ResultJson.ok(publicView(run));
    }

    public ResultJson runDetail(String id, String runId, HttpServletRequest request) {
        Object keyId = request.getAttribute(SecurityConfig.ATTR_API_KEY_ID);
        String apiKeyId = keyId == null ? null : String.valueOf(keyId);
        apiKeyService.requireScope(apiKeyId, ApiKeyService.SCOPE_WORKFLOW_RUN);
        return ResultJson.ok(publicView(workflowService.getRunForApi(id, runId, apiKeyId)));
    }

    public ResultJson webhook(String token, WorkflowWebhookRequest body) {
        WorkflowRun run = workflowService.runByWebhook(token, body == null ? Map.of() : body.toMap());
        return ResultJson.ok(Map.of("runId", run.getId(), "status", run.getStatus()));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> inputsOf(Object raw) {
        return raw instanceof Map ? (Map<String, Object>) raw : Map.of();
    }

    private Map<String, Object> publicView(WorkflowRun run) {
        if (run == null) return Map.of();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", run.getId());
        m.put("workflowId", run.getWorkflowId());
        m.put("status", run.getStatus());
        m.put("triggerType", run.getTriggerType());
        m.put("version", run.getVersion());
        m.put("inputs", asJson(run.getInputs(), false));
        m.put("outputs", asJson(run.getOutputs(), false));
        m.put("nodeTraces", asJson(run.getNodeTraces(), true));
        m.put("error", run.getError());
        m.put("startedAt", run.getStartedAt());
        m.put("finishedAt", run.getFinishedAt());
        m.put("durationMs", run.getDurationMs());
        return m;
    }

    private Object asJson(String raw, boolean array) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return array ? com.alibaba.fastjson2.JSON.parseArray(raw) : com.alibaba.fastjson2.JSON.parse(raw);
        } catch (RuntimeException e) {
            return raw;
        }
    }
}
