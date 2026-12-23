package com.wenqu.ai.service.workflow;

import java.util.LinkedHashMap;
import java.util.Map;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.mapper.WorkflowMapper;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.thread.ThreadPoolManager;
import lombok.extern.slf4j.Slf4j;

/**
 * 工作流运行终态回调（从 {@link WorkflowService} 抽出）。
 *
 * <p>只发三种终态（success/failed/timeout）：挂起待审核不是终态，发出去外部系统会误以为跑完了。
 * 回调是<b>旁路</b>——异步 POST、失败只告警，绝不反过来影响运行收口；签名与地址校验统一走
 * {@link com.wenqu.ai.util.OutboundWebhook}（与智能体轮终回调同一份口径）。
 */
@Slf4j
final class WorkflowCallbackNotifier {

    private final WorkflowMapper workflowMapper;

    WorkflowCallbackNotifier(WorkflowMapper workflowMapper) {
        this.workflowMapper = workflowMapper;
    }

    /** 终态回调（仅 success/failed/timeout）：异步 POST，失败只告警、不影响运行收口 */
    void fire(WorkflowRun run) {
        String status = run.getStatus();
        if (!WorkflowRunStatus.SUCCESS.equals(status) && !WorkflowRunStatus.FAILED.equals(status)
                && !WorkflowRunStatus.TIMEOUT.equals(status)){ return; }
        Workflow wf = run.getWorkflowId() == null ? null : workflowMapper.selectById(run.getWorkflowId());
        if (wf == null || wf.getCallbackUrl() == null || wf.getCallbackUrl().isBlank()){ return; }
        final String url = wf.getCallbackUrl().trim();
        final String secret = wf.getCallbackSecret();
        final String body = JSON.toJSONString(payload(run, status));
        ThreadPoolManager.execute(() -> post(url, body, secret, run.getId()));
    }

    private static Map<String, Object> payload(WorkflowRun run, String status) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("runId", run.getId());
        payload.put("workflowId", run.getWorkflowId());
        payload.put("status", status);
        payload.put("triggerType", run.getTriggerType());
        payload.put("version", run.getVersion());
        payload.put("startedAt", run.getStartedAt() == null ? null : run.getStartedAt().toString());
        payload.put("finishedAt", run.getFinishedAt() == null ? null : run.getFinishedAt().toString());
        payload.put("durationMs", run.getDurationMs());
        payload.put("outputs", WorkflowDslCodecs.parseJsonObject(run.getOutputs()));
        payload.put("error", run.getError());
        return payload;
    }

    /** 回调出站（HMAC-SHA256 签名头 X-Wenqu-Signature；10s 超时；失败只告警） */
    private static void post(String url, String body, String secret, String runId) {
        com.wenqu.ai.util.OutboundWebhook.Receipt r = com.wenqu.ai.util.OutboundWebhook.post(
                url, "workflow.run.finished", Map.of("X-Wenqu-Run-Id", runId), secret, body);
        if (r.error() != null) {
            log.warn("[WORKFLOW] 回调失败（不影响运行）：run={} url={} err={}", runId, url, r.error());
        } else if (r.status() >= 300) {
            log.warn("[WORKFLOW] 回调返回非 2xx：run={} status={} url={}", runId, r.status(), url);
        } else {
            log.info("[WORKFLOW] 回调成功：run={} url={}", runId, url);
        }
    }
}
