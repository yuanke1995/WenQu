package com.wenqu.ai.service.openrun;

import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.mapper.OpenRunMapper;
import com.wenqu.ai.model.OpenRun;
import com.wenqu.ai.service.webhook.AgentWebhookService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 对外开放运行的终态落库与 run.finished 出站 webhook（{@link OpenRunService} 的收口协作者）。
 *
 * <p>从 {@link OpenRunService} 拆出，保持落库字段、日志与出站口径不变。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OpenRunFinisher {

    private final OpenRunMapper mapper;
    private final RunEventReplay replay;
    private final AgentWebhookService agentWebhookService;

    void finish(String runId, OpenRunEmitter.Terminal t) {
        LocalDateTime now = LocalDateTime.now();
        mapper.update(null, new LambdaUpdateWrapper<OpenRun>()
                .eq(OpenRun::getRunId, runId)
                .set(OpenRun::getStatus, t.status())
                .set(OpenRun::getErrorCode, t.code())
                .set(OpenRun::getErrorMessage, t.message() == null ? null : trim(t.message(), 500))
                .set(OpenRun::getAnswer, t.answer() == null ? null : trim(t.answer(), 4000))
                .set(OpenRun::getFinishTime, now));
        log.info("[OPEN-RUN] 终态 run={} status={}", runId, t.status());
        // run.finished 出站：done/error 都只经过这一个收敛点，天然单发。
        // agent.turn.finished 已在 AgentWebhookService 按 sourceName=open-run 跳过，不会双终态。
        // 出站是旁路，任何异常都不许反过来影响问答收口。
        try {
            OpenRun row = mapper.selectById(runId);
            if (row == null){ return; }
            String content = t.answer() == null ? "" : t.answer();
            String terminal = replay.terminalData(runId);
            if (terminal != null) {
                try {
                    String fc = JSON.parseObject(terminal).getString("finalContent");
                    if (fc != null && !fc.isBlank()){ content = fc; }
                } catch (Exception ignored) {
                    // 终态帧不是预期 JSON 时沿用摘录，不为此中断回调
                }
            }
            long elapsed = row.getCreateTime() == null ? 0L
                    : Duration.between(row.getCreateTime(), now).toMillis();
            agentWebhookService.onRunFinished(new AgentWebhookService.RunEvent(runId, row.getUid(),
                    row.getAgentId(), row.getApiKeyId(), row.getSessionId(), t.status(), t.code(),
                    t.message(), content, elapsed));
        } catch (Exception e) {
            log.warn("[OPEN-RUN] run.finished 出站异常（旁路）: run={} : {}", runId, e.getMessage());
        }
    }

    private static String trim(String s, int max) {
        if (s == null){ return null; }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
