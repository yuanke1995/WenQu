package com.wenqu.ai.service.workflowapi;

import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;
import com.wenqu.ai.config.SecurityConfig;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.WorkflowRunApiRequest;
import com.wenqu.ai.dto.WorkflowWebhookRequest;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.quota.QuotaSubjectResolver;
import com.wenqu.ai.service.auth.ApiKeyService;
import com.wenqu.ai.service.ops.RateLimitService;
import com.wenqu.ai.service.workflow.WorkflowService;
import com.wenqu.ai.vo.workflow.WorkflowApiRunVo;
import com.wenqu.ai.vo.workflow.WorkflowWebhookVo;
import lombok.RequiredArgsConstructor;

/** 对外工作流 API：Key scope 校验、inputs 解包与 run 公共视图拼装。 */
@Service
@RequiredArgsConstructor
public class WorkflowApiWebService {

    private final WorkflowService workflowService;
    private final ApiKeyService apiKeyService;
    private final RateLimitService rateLimitService;

    public ResultJson<WorkflowApiRunVo> run(String id, WorkflowRunApiRequest body, HttpServletRequest request) {
        Map<String, Object> inputs = inputsOf(body == null ? null : body.getInputs());
        Object keyId = request.getAttribute(SecurityConfig.ATTR_API_KEY_ID);
        String apiKeyId = keyId == null ? null : String.valueOf(keyId);
        apiKeyService.requireScope(apiKeyId, ApiKeyService.SCOPE_WORKFLOW_RUN);
        rateLimitService.checkRateLimit("workflowRun", QuotaSubjectResolver.rateIdentityOrUser(apiKeyId, null));
        WorkflowRun run = workflowService.runByApi(id, inputs, apiKeyId);
        return ResultJson.ok(publicView(run));
    }

    public ResultJson<WorkflowApiRunVo> runDetail(String id, String runId, HttpServletRequest request) {
        Object keyId = request.getAttribute(SecurityConfig.ATTR_API_KEY_ID);
        String apiKeyId = keyId == null ? null : String.valueOf(keyId);
        apiKeyService.requireScope(apiKeyId, ApiKeyService.SCOPE_WORKFLOW_RUN);
        return ResultJson.ok(publicView(workflowService.getRunForApi(id, runId, apiKeyId)));
    }

    public ResultJson<WorkflowWebhookVo> webhook(String token, WorkflowWebhookRequest body) {
        String identity = QuotaSubjectResolver.rateIdentity();
        rateLimitService.checkRateLimit("workflowRun",
                identity != null ? identity : "webhook:" + token);
        WorkflowRun run = workflowService.runByWebhook(token, body == null ? Map.of() : body.toMap());
        return ResultJson.ok(new WorkflowWebhookVo(run.getId(), run.getStatus()));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> inputsOf(Object raw) {
        return raw instanceof Map ? (Map<String, Object>) raw : Map.of();
    }

    private WorkflowApiRunVo publicView(WorkflowRun run) {
        if (run == null){ return null; }
        return new WorkflowApiRunVo(
                run.getId(),
                run.getWorkflowId(),
                run.getStatus(),
                run.getTriggerType(),
                run.getVersion(),
                asJson(run.getInputs(), false),
                asJson(run.getOutputs(), false),
                asJson(run.getNodeTraces(), true),
                run.getError(),
                run.getStartedAt(),
                run.getFinishedAt(),
                run.getDurationMs());
    }

    private Object asJson(String raw, boolean array) {
        if (raw == null || raw.isBlank()){ return null; }
        try {
            return array ? com.alibaba.fastjson2.JSON.parseArray(raw) : com.alibaba.fastjson2.JSON.parse(raw);
        } catch (RuntimeException e) {
            return raw;
        }
    }
}
