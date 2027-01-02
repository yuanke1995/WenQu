package com.wenqu.ai.service.webhook;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.chat.TurnPersister;
import com.wenqu.ai.service.chat.TurnSource;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 统一事件发布门面：承接旧 {@code AgentWebhookService.onTurnFinished / onRunFinished} 调用，
 * 并把轮终事件与消息落库包进同一个事务（事务性 outbox，不再有「消息在而事件丢」的窗口）。
 *
 * <p>旧 v1 投递机制已由 {@link WebhookEventPublisher} + {@link WebhookDeliveryWorker} 接管；
 * 本类保留兼容入口，避免改动引擎大量调用点，同时保证新订阅体系全量生效。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentWebhookService {

    public static final String EVENT_TURN_FINISHED = WebhookEventPublisher.EVENT_TURN_FINISHED;
    public static final String EVENT_RUN_FINISHED = WebhookEventPublisher.EVENT_RUN_FINISHED;

    /** 轮终出站事件包（兼容旧调用点） */
    public record TurnFinishReq(ChatCommand cmd, String turnId, String status, String failure,
                                String finalContent, String messageId, Map<String, Object> tokens,
                                List<Map<String, Object>> artifacts, long elapsedMs) {
    }

    /** run 终态出站事件包（兼容旧调用点） */
    public record RunEvent(String runId, String uid, String agentId, String apiKeyId, String sessionId,
                           String status, String errorCode, String errorMessage, String content,
                           long elapsedMs) {
    }

    public static final String EVENT_APPROVAL_REQUIRED = WebhookEventPublisher.EVENT_APPROVAL_REQUIRED;
    public static final String EVENT_APPROVAL_RESOLVED = WebhookEventPublisher.EVENT_APPROVAL_RESOLVED;
    public static final String EVENT_ASKUSER_REQUIRED = WebhookEventPublisher.EVENT_ASKUSER_REQUIRED;
    public static final String EVENT_ASKUSER_RESOLVED = WebhookEventPublisher.EVENT_ASKUSER_RESOLVED;

    /** 消息落库 + outbox 事务输入 */
    public record TurnCommit(TurnPersister.Input input, TurnFinishReq webhook,
                             String agentName, boolean apiKey) {
    }

    private final WebhookEventPublisher publisher;
    private final TransactionTemplate transactionTemplate;

    /** 一轮结束：直接写 outbox（用于 failLoud 等没有消息落库的路径） */
    public void onTurnFinished(TurnFinishReq req) {
        try {
            publishTurn(req, null, false);
        } catch (Exception e) {
            log.warn("[WEBHOOK] 轮终 outbox 写入异常（旁路）: {}", e.getMessage());
        }
    }

    /** run 终态：直接写 outbox */
    public void onRunFinished(RunEvent event) {
        try {
            publishRun(event);
        } catch (Exception e) {
            log.warn("[WEBHOOK] run.finished outbox 写入异常（旁路）: {}", e.getMessage());
        }
    }

    /** 由 AgentxTurnPersister 在事务内调用：写轮终 outbox */
    public void publishTurn(TurnFinishReq req, String agentName, boolean apiKey) {
        if (req == null || req.cmd() == null){ return; }
        ChatCommand cmd = req.cmd();
        if (!topLevelAllowed(cmd)){ return; }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("turnId", req.turnId());
        data.put("sessionId", cmd.getSessionId());
        data.put("messageId", req.messageId());
        data.put("agentId", cmd.getAgentId());
        data.put("agentName", agentName == null ? "" : agentName);
        data.put("source", sourceOf(cmd));
        data.put("status", req.status());
        if (req.failure() != null && !req.failure().isBlank()){
            data.put("failure", req.failure());
        }
        data.put("finalContent", clipContent(req.finalContent()));
        data.put("artifacts", req.artifacts() == null ? List.of() : req.artifacts());
        data.put("tokens", req.tokens() == null ? Map.of() : req.tokens());
        data.put("elapsedMs", req.elapsedMs());
        if (apiKey || cmd.isApiKey()){
            data.put("apiKeyId", cmd.getApiKeyId());
        }
        publisher.publish(new WebhookEventPublisher.Event(EVENT_TURN_FINISHED,
                cmd.getUserId(), cmd.getAgentId(), cmd.getSessionId(), req.turnId(),
                req.messageId(), null,
                cmd.getSource(), cmd.getSourceName(), cmd.isGuestMode(),
                apiKey || cmd.isApiKey(), data));
    }

    /** 审批/提问挂起或结果事件（供外部回调订阅使用） */
    public void publishHitl(String event, ChatCommand cmd, String turnId, Map<String, Object> data) {
        if (cmd == null || !WebhookEventPublisher.ALL_EVENTS.contains(event)){ return; }
        try {
            publisher.publish(new WebhookEventPublisher.Event(event, cmd.getUserId(), cmd.getAgentId(),
                    cmd.getSessionId(), turnId, null, null, cmd.getSource(), cmd.getSourceName(),
                    cmd.isGuestMode(), cmd.isApiKey(), data == null ? Map.of() : data));
        } catch (Exception e) {
            log.warn("[WEBHOOK] {} outbox 写入异常（旁路）: {}", event, e.getMessage());
        }
    }

    /** 消息落库与轮终 outbox 同事务：任一失败一起回滚，HTTP 投递仍异步 */
    public String persistAndPublish(TurnCommit commit) {
        return transactionTemplate.execute(status -> {
            String messageId = new TurnPersister(null, null).persist(commit.input());
            publishTurn(commit.webhook(), commit.agentName(), commit.apiKey());
            return messageId;
        });
    }

    /** 写 run.finished outbox */
    public void publishRun(RunEvent event) {
        if (event == null || event.runId() == null || event.runId().isBlank()){ return; }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("runId", event.runId());
        data.put("sessionId", event.sessionId());
        data.put("agentId", event.agentId());
        data.put("status", event.status());
        if (event.errorCode() != null && !event.errorCode().isBlank()){
            data.put("errorCode", event.errorCode());
        }
        if (event.errorMessage() != null && !event.errorMessage().isBlank()){
            data.put("errorMessage", event.errorMessage());
        }
        data.put("finalContent", clipContent(event.content()));
        data.put("elapsedMs", event.elapsedMs());
        if (event.apiKeyId() != null && !event.apiKeyId().isBlank()){
            data.put("apiKeyId", event.apiKeyId());
        }
        publisher.publish(new WebhookEventPublisher.Event(EVENT_RUN_FINISHED,
                event.uid(), event.agentId(), event.sessionId(), null, null, event.runId(),
                TurnSource.OPENRUN, "open-run", false, true, data));
    }

    private static String clipContent(String content) {
        String text = content == null ? "" : content;
        return text.length() > WebhookEventPublisher.CONTENT_MAX_CHARS
                ? text.substring(0, WebhookEventPublisher.CONTENT_MAX_CHARS)
                        + "\n…（超长截断，完整正文请按 messageId 回查）"
                : text;
    }

    /** 默认过滤：open-run 由 run.finished 单点发；其余只发用户/API Key 顶层轮 */
    static boolean topLevelAllowed(ChatCommand cmd) {
        if ("open-run".equals(cmd.getSourceName())
                || TurnSource.OPENRUN.equalsIgnoreCase(cmd.getSource())){ return false; }
        if (cmd.getParentSessionId() != null && !cmd.getParentSessionId().isBlank()){ return false; }
        return WebhookEventPublisher.defaultSourceAllowed(new WebhookEventPublisher.Event(
                EVENT_TURN_FINISHED, cmd.getUserId(), cmd.getAgentId(), cmd.getSessionId(),
                null, null, null, cmd.getSource(), cmd.getSourceName(), cmd.isGuestMode(),
                cmd.isApiKey(), Map.of()));
    }


    static String sourceOf(ChatCommand cmd) {
        if (cmd.getSource() == null || cmd.getSource().isBlank()){
            return cmd.isApiKey() ? "api_key" : "web";
        }
        return cmd.getSource();
    }
}
