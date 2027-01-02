package com.wenqu.ai.run;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Service;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.agent.hitl.HitlOutcome;
import com.wenqu.ai.agentx.SessionToolGrants;
import com.wenqu.ai.mapper.SessionMapper;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.service.webhook.WebhookEventPublisher;
import com.wenqu.ai.model.ToolApproval;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 人在回路裁决写口：CAS 卡片 + 写 answer 命令 + Run 回 QUEUED，并唤醒调度器。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RunAnswerService {

    private final ToolApprovalMapper approvals;
    private final RunInteractionService interactions;
    private final RunScheduler scheduler;
    private final SessionToolGrants sessionToolGrants;
    private final SessionMapper sessionMapper;
    private final WebhookEventPublisher webhookPublisher;

    /** 裁决参数包（避免 8 个散参）。 */
    private record Decision(String cardId, String kind, String cardStatus, boolean approved,
                            String reason, String answer, String outcome, String actorUid) {
    }

    public HitlOutcome approval(String cardId, boolean approved, String reason, boolean forSession,
                                String actorUid) {
        ToolApproval card = approvals.selectById(cardId);
        if (card == null || "askUser".equals(card.getToolName()) || "planApproval".equals(card.getToolName())) {
            return HitlOutcome.NOT_FOUND;
        }
        if (actorUid != null && !actorUid.equals(card.getUserId())) {
            return HitlOutcome.FORBIDDEN;
        }
        if (!"PENDING".equals(card.getStatus())) {
            return HitlOutcome.GONE;
        }
        HitlOutcome outcome = deliver(card, new Decision(cardId, "approval", approved ? "APPROVED" : "REJECTED",
                approved, reason, null, "approve", actorUid));
        if (outcome == HitlOutcome.DELIVERED && approved && forSession) {
            sessionToolGrants.grant(sessionToolGrants.scopeKeyForApproval(card), card.getToolName());
        }
        return outcome;
    }

    public HitlOutcome ask(String cardId, String answerText, String actorUid) {
        ToolApproval card = approvals.selectById(cardId);
        if (card == null || !"askUser".equals(card.getToolName())) {
            return HitlOutcome.NOT_FOUND;
        }
        if (actorUid != null && !actorUid.equals(card.getUserId())) {
            return HitlOutcome.FORBIDDEN;
        }
        if (!"PENDING".equals(card.getStatus())) {
            return HitlOutcome.GONE;
        }
        return deliver(card, new Decision(cardId, "ask", "ANSWERED", true, null, answerText,
                "accept", actorUid));
    }

    public HitlOutcome plan(String cardId, boolean approved, String reason, String outcome, String actorUid) {
        ToolApproval card = approvals.selectById(cardId);
        if (card == null || !"planApproval".equals(card.getToolName())) {
            return HitlOutcome.NOT_FOUND;
        }
        if (actorUid != null && !actorUid.equals(card.getUserId())) {
            return HitlOutcome.FORBIDDEN;
        }
        if (!"PENDING".equals(card.getStatus())) {
            return HitlOutcome.GONE;
        }
        String finalOutcome = outcome == null ? (approved ? "approve" : "reject") : outcome;
        return deliver(card, new Decision(cardId, "plan", approved ? "APPROVED" : "REJECTED",
                approved, reason, null, finalOutcome, actorUid));
    }

    private HitlOutcome deliver(ToolApproval card, Decision d) {
        String runId = card.getRunId() == null || card.getRunId().isBlank()
                ? card.getOwnerId() : card.getRunId();
        if (runId == null || runId.isBlank()) {
            return HitlOutcome.GONE;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("cardId", d.cardId());
        payload.put("kind", d.kind());
        payload.put("approved", d.approved());
        payload.put("cardStatus", d.cardStatus());
        if (d.reason() != null) {
            payload.put("reason", d.reason());
        }
        if (d.answer() != null) {
            payload.put("answer", d.answer());
        }
        payload.put("outcome", d.outcome());
        RunAnswerSpec spec = new RunAnswerSpec(runId, d.cardId(), d.cardStatus(), d.answer(), null,
                JSON.toJSONString(payload), d.cardId() + "|" + d.cardStatus(), d.actorUid());
        AnswerOutcome result = interactions.answer(spec);
        if (result == AnswerOutcome.ACCEPTED) {
            publishResolved(card, d);
            scheduler.wake(runId);
            return HitlOutcome.DELIVERED;
        }
        if (result == AnswerOutcome.IDEMPOTENT) {
            return HitlOutcome.DELIVERED;
        }
        if (result == AnswerOutcome.TERMINAL) {
            return HitlOutcome.GONE;
        }
        if (result == AnswerOutcome.NOT_FOUND) {
            return HitlOutcome.NOT_FOUND;
        }
        return HitlOutcome.BUSY_RETRY;
    }

    /** 裁决成功后写一条 resolved 事件（会话反查智能体；查不到则不发，不阻断裁决） */
    private void publishResolved(ToolApproval card, Decision d) {
        try {
            Session session = card.getSessionId() == null ? null : sessionMapper.selectById(card.getSessionId());
            String agentId = session == null ? null : session.getAgentId();
            if (agentId == null || agentId.isBlank()){ return; }
            String event = "askUser".equals(card.getToolName())
                    ? WebhookEventPublisher.EVENT_ASKUSER_RESOLVED
                    : WebhookEventPublisher.EVENT_APPROVAL_RESOLVED;
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("approvalId", card.getId());
            data.put("askId", card.getId());
            data.put("turnId", card.getTurnId());
            data.put("sessionId", card.getSessionId());
            data.put("agentId", agentId);
            data.put("decision", d.cardStatus().toLowerCase());
            if (d.reason() != null){ data.put("reason", d.reason()); }
            if (d.answer() != null){ data.put("answer", d.answer()); }
            webhookPublisher.publish(new WebhookEventPublisher.Event(event, card.getUserId(), agentId,
                    card.getSessionId(), card.getTurnId(), card.getId(), null, "user", null,
                    false, false, data));
        } catch (Exception e) {
            log.warn("[WEBHOOK] resolved 事件写入异常（旁路）: {}", e.getMessage());
        }
    }
}
