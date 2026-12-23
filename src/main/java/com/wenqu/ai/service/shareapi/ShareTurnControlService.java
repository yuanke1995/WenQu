package com.wenqu.ai.service.shareapi;

import java.util.List;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.agent.hitl.HitlCardService;
import com.wenqu.ai.agent.hitl.HitlOutcome;
import com.wenqu.ai.agent.hitl.PlanDecision;
import com.wenqu.ai.dto.HitlAskRequest;
import com.wenqu.ai.dto.HitlPlanApprovalRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.ToolApproval;
import com.wenqu.ai.service.agents.AgentShareService;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.service.ops.RateLimitService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.vo.chat.ChatRunStatusVo;
import com.wenqu.ai.vo.hitl.HitlAskCardsVo;
import com.wenqu.ai.vo.hitl.HitlPlanCardsVo;
import lombok.RequiredArgsConstructor;

/** 游客轮次控制与人在回路：运行状态、接流/停止、提问作答/恢复、计划裁决/恢复。 */
@Service
@RequiredArgsConstructor
public class ShareTurnControlService {
    private final ShareTenantGuard guard;
    private final RateLimitService rateLimitService;
    private final AgentShareService agentShareService;
    private final SessionService sessionService;
    private final ChatRunRuntime runtime;
    private final AuditService audit;
    private final HitlCardService cards;

    public ResultJson<ChatRunStatusVo> guestRunStatus(String token, String sessionId, String visitorId,
                                                      HttpServletRequest request) {
        if (sessionId == null || sessionId.isBlank() || visitorId == null || visitorId.isBlank()) {
            return ResultJson.error("缺少会话 ID 或访客 ID");
        }
        agentShareService.resolveGuest(token);
        rateLimitService.checkRateLimit("chat", "ip:" + guard.clientIp(request));
        String visitorUid = AgentShareService.visitorUid(visitorId);
        sessionService.assertOwned(sessionId.trim(), visitorUid);
        return ResultJson.ok(runtime.runStatus(sessionId.trim(), visitorUid));
    }

    public SseEmitter guestResumeChatTurn(String token, String sessionId, String visitorId,
                                          HttpServletRequest request) {
        SseEmitter emitter = new SseEmitter(0L);
        if (sessionId == null || sessionId.isBlank() || visitorId == null || visitorId.isBlank()) {
            emitter.complete();
            return emitter;
        }
        try {
            agentShareService.resolveGuest(token);
            rateLimitService.checkRateLimit("chat", "ip:" + guard.clientIp(request));
            String visitorUid = AgentShareService.visitorUid(visitorId);
            sessionService.assertOwned(sessionId.trim(), visitorUid);
            runtime.resumeTurn(sessionId.trim(), visitorUid, emitter);
        } catch (Exception e) {
            runtime.resumeTurn(sessionId.trim(), null, emitter);
        }
        return emitter;
    }

    public ResultJson<String> guestStopChatTurn(String token, String sessionId, String visitorId,
                                        HttpServletRequest request) {
        if (sessionId == null || sessionId.isBlank() || visitorId == null || visitorId.isBlank()) {
            return ResultJson.error("缺少会话 ID 或访客 ID");
        }
        var ctx = agentShareService.resolveGuest(token);
        rateLimitService.checkRateLimit("chat", "ip:" + guard.clientIp(request));
        String visitorUid = AgentShareService.visitorUid(visitorId);
        sessionService.assertOwned(sessionId.trim(), visitorUid);
        boolean stopped = runtime.stopTurn(sessionId.trim(), ctx.owner().getUid());
        audit.record("[AUDIT] 游客停止本轮 ip={} agent={} session={} stopped={}",
                guard.clientIp(request), ctx.agent().getId(), sessionId.trim(), stopped);
        return ResultJson.ok(stopped ? "已停止本轮" : "这一会话没有在跑的回答（可能刚结束）");
    }

    public ResultJson<String> guestAnswerAsk(String token, String askId, String visitorId, HitlAskRequest body,
                                     HttpServletRequest request) {
        if (visitorId == null || visitorId.isBlank()) {
            return ResultJson.error("缺少访客 ID");
        }
        var ctx = agentShareService.resolveGuest(token);
        rateLimitService.checkRateLimit("chat", "ip:" + guard.clientIp(request));
        String visitorUid = AgentShareService.visitorUid(visitorId);
        ToolApproval row = cards.findCard(askId);
        if (row == null) {
            return ResultJson.error("提问不存在或已结束");
        }
        sessionService.assertOwned(row.getSessionId(), visitorUid);
        boolean ignore = body != null && Boolean.TRUE.equals(body.getIgnore());
        HitlCardService.AskDecision decision = ignore
                ? HitlCardService.AskDecision.ignore()
                : HitlCardService.AskDecision.answer(answers(body));
        // 归属已由会话 assertOwned 确认（行记的是发布者 uid）：actorUid 传 null 跳过 uid 比对
        HitlOutcome outcome = cards.resolveAsk(askId, decision, null);
        boolean ok = outcome == HitlOutcome.DELIVERED || outcome == HitlOutcome.LATE_ANSWER;
        audit.record("[AUDIT] 游客回答提问 ip={} agent={} session={} ask={} ignore={} outcome={}",
                guard.clientIp(request), ctx.agent().getId(), row.getSessionId(), askId, ignore, outcome);
        if (!ok) {
            if (outcome == HitlOutcome.BUSY_RETRY) {
                return ResultJson.error("这一步还在执行上一步，请稍后再点一次（卡片仍有效）");
            }
            return ResultJson.error("这一轮的提问已失效（服务已重启或本轮已收尾），请重新提问");
        }
        return ResultJson.ok(ignore ? "已忽略，智能体将自行判断" : "已提交");
    }

    public ResultJson<HitlAskCardsVo> guestPendingAsks(String token, String sessionId, String visitorId,
                                       HttpServletRequest request) {
        if (sessionId == null || sessionId.isBlank() || visitorId == null || visitorId.isBlank()) {
            return ResultJson.ok(new HitlAskCardsVo(List.of()));
        }
        rateLimitService.checkRateLimit("share-read", "ip:" + guard.clientIp(request));
        agentShareService.resolveGuest(token);
        String visitorUid = AgentShareService.visitorUid(visitorId);
        sessionService.assertOwned(sessionId.trim(), visitorUid);
        var items = cards.listPendingAsksForSession(sessionId.trim()).stream()
                .filter(x -> !x.continued()).toList();
        return ResultJson.ok(new HitlAskCardsVo(items));
    }

    public ResultJson<String> guestResolvePlan(String token, String planApprovalId, String visitorId,
                                       HitlPlanApprovalRequest body, HttpServletRequest request) {
        if (visitorId == null || visitorId.isBlank()) {
            return ResultJson.error("缺少访客 ID");
        }
        var ctx = agentShareService.resolveGuest(token);
        rateLimitService.checkRateLimit("chat", "ip:" + guard.clientIp(request));
        String visitorUid = AgentShareService.visitorUid(visitorId);
        ToolApproval row = cards.findCard(planApprovalId);
        if (row == null) {
            return ResultJson.error("计划卡不存在或已结束");
        }
        sessionService.assertOwned(row.getSessionId(), visitorUid);
        PlanDecision verdict = planDecisionOf(body);
        // 归属已由会话 assertOwned 确认（行记的是发布者 uid）：actorUid 传 null 跳过 uid 比对
        HitlOutcome outcome = cards.resolvePlan(planApprovalId, verdict, null);
        audit.record("[AUDIT] 游客裁决计划 ip={} agent={} session={} plan={} approved={} revise={} supersede={} outcome={}",
                guard.clientIp(request), ctx.agent().getId(), row.getSessionId(), planApprovalId,
                verdict.approved(), verdict.revise(), verdict.supersede(), outcome);
        if (outcome != HitlOutcome.DELIVERED) {
            if (outcome == HitlOutcome.BUSY_RETRY) {
                return ResultJson.error("这一步还在执行上一步，请稍后再点一次（卡片仍有效）");
            }
            return ResultJson.error("这一轮的计划已失效（服务已重启或已收尾），请重新提问");
        }
        return ResultJson.ok(verdict.approved() ? "已批准" : "已退回");
    }

    public ResultJson<HitlPlanCardsVo> guestPendingPlans(String token, String sessionId, String visitorId,
                                        HttpServletRequest request) {
        if (sessionId == null || sessionId.isBlank() || visitorId == null || visitorId.isBlank()) {
            return ResultJson.ok(new HitlPlanCardsVo(List.of()));
        }
        rateLimitService.checkRateLimit("share-read", "ip:" + guard.clientIp(request));
        agentShareService.resolveGuest(token);
        String visitorUid = AgentShareService.visitorUid(visitorId);
        sessionService.assertOwned(sessionId.trim(), visitorUid);
        return ResultJson.ok(new HitlPlanCardsVo(cards.listPendingPlansForSession(sessionId.trim())));
    }

    private static PlanDecision planDecisionOf(HitlPlanApprovalRequest body) {
        boolean approved = body != null && Boolean.TRUE.equals(body.getApproved());
        boolean revise = body != null && Boolean.TRUE.equals(body.getRevise());
        boolean supersede = body != null && Boolean.TRUE.equals(body.getSupersede());
        Object p = body == null ? null : body.getPlan();
        return PlanDecision.of(approved, revise, supersede, p == null ? null : String.valueOf(p));
    }

    private static List<String> answers(HitlAskRequest body) {
        if (body == null || body.getAnswers() == null) {
            return List.of();
        }
        return body.getAnswers().stream().filter(x -> x != null).map(String::valueOf).toList();
    }
}
