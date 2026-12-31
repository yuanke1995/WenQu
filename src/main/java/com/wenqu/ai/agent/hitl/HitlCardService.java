package com.wenqu.ai.agent.hitl;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.model.ToolApproval;
import com.wenqu.ai.run.RunAnswerService;
import com.wenqu.ai.vo.hitl.HitlApprovalRecordVo;
import com.wenqu.ai.vo.hitl.HitlAskCardVo;
import com.wenqu.ai.vo.hitl.HitlPlanCardVo;
import com.wenqu.ai.vo.hitl.HitlToolApprovalVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 人在回路裁决的唯一入口：CAS 卡片 + 写 answer 命令 + Run 回 QUEUED（委托 {@link RunAnswerService}）。
 * <p>卡片表 {@code c_ai_tool_approval} 是待办真相源；是否可答由 Run 持久状态与命令面保证，不依赖进程内句柄。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HitlCardService {

    private final HitlCardStore store;
    private final RunAnswerService runAnswer;

    /** 提问卡的裁决：作答（答案数组）或忽略（不代答）。 */
    public record AskDecision(boolean ignored, List<String> answers) {

        public static AskDecision answer(List<String> answers) {
            return new AskDecision(false, answers == null ? List.of() : answers);
        }

        public static AskDecision ignore() {
            return new AskDecision(true, List.of());
        }
    }

    public HitlOutcome resolveAsk(String askId, AskDecision decision, String actorUid) {
        ToolApproval rec = store.findApproval(askId);
        if (rec == null || !"askUser".equals(rec.getToolName())) {
            return HitlOutcome.NOT_FOUND;
        }
        if (actorUid != null && !actorUid.equals(rec.getUserId())) {
            log.warn("[ASK] 答题人非本轮用户，拒绝: askId={} by={}", askId, actorUid);
            return HitlOutcome.FORBIDDEN;
        }
        if ("CONTINUED".equals(rec.getStatus())) {
            return closeLateAnswer(askId, decision);
        }
        if (!"PENDING".equals(rec.getStatus())) {
            return HitlOutcome.GONE;
        }
        String text = decision.ignored() ? AskAnswerText.IGNORED : AskAnswerText.toModelText(decision.answers());
        return runAnswer.ask(askId, text, actorUid);
    }

    private HitlOutcome closeLateAnswer(String askId, AskDecision decision) {
        if (decision.ignored()) {
            return HitlOutcome.GONE;
        }
        return store.closeContinued(askId, JSON.toJSONString(decision.answers()))
                ? HitlOutcome.LATE_ANSWER : HitlOutcome.GONE;
    }

    public HitlOutcome resolveApproval(String approvalId, boolean approved, String reason,
                                       boolean forSession, String actorUid) {
        ToolApproval rec = store.findApproval(approvalId);
        if (rec == null || isTalkCard(rec.getToolName())) {
            return HitlOutcome.NOT_FOUND;
        }
        if (actorUid != null && !actorUid.equals(rec.getUserId())) {
            log.warn("[TOOL] 审批人非本轮用户，拒绝: approvalId={} by={}", approvalId, actorUid);
            return HitlOutcome.FORBIDDEN;
        }
        if (!"PENDING".equals(rec.getStatus())) {
            return HitlOutcome.GONE;
        }
        return runAnswer.approval(approvalId, approved, reason, forSession, actorUid);
    }

    public HitlOutcome resolvePlan(String planApprovalId, PlanDecision decision, String actorUid) {
        ToolApproval rec = store.findApproval(planApprovalId);
        if (rec == null || !"planApproval".equals(rec.getToolName())) {
            return HitlOutcome.NOT_FOUND;
        }
        if (actorUid != null && !actorUid.equals(rec.getUserId())) {
            log.warn("[PLAN] 裁决人非本轮用户，拒绝: id={} by={}", planApprovalId, actorUid);
            return HitlOutcome.FORBIDDEN;
        }
        if (!"PENDING".equals(rec.getStatus())) {
            return HitlOutcome.GONE;
        }
        return runAnswer.plan(planApprovalId, decision.approved(), decision.reason(),
                decision.outcome(), actorUid);
    }

    private static boolean isTalkCard(String toolName) {
        return "askUser".equals(toolName) || "planApproval".equals(toolName);
    }

    /** 「本次会话都允许」后把同工具仍挂着的其它卡一并批准。 */
    public List<String> resolveSiblingsAfterSessionGrant(String approvalId) {
        ToolApproval rec = store.findApproval(approvalId);
        if (rec == null || rec.getSessionId() == null) {
            return List.of();
        }
        List<String> resolved = new ArrayList<>();
        for (HitlToolApprovalVo vo : store.listPendingApprovals(rec.getSessionId(), rec.getUserId(),
                id -> true)) {
            if (approvalId.equals(vo.approvalId()) || !rec.getToolName().equals(vo.tool())) {
                continue;
            }
            if (runAnswer.approval(vo.approvalId(), true, null, true, rec.getUserId()) == HitlOutcome.DELIVERED) {
                resolved.add(vo.approvalId());
            }
        }
        return resolved;
    }

    public ToolApproval findCard(String id) {
        return store.findApproval(id);
    }

    public ToolApproval getApproval(String approvalId, String uid) {
        return store.getApproval(approvalId, uid);
    }

    public HitlApprovalRecordVo getApprovalView(String approvalId, String uid) {
        return store.getApprovalView(approvalId, uid);
    }

    public int planVersionOf(String planApprovalId) {
        return store.planVersionOf(planApprovalId);
    }

    public String parsePlanDraft(String argsJson) {
        return store.parsePlanDraft(argsJson);
    }

    public long pendingInteractionRemainingMs(String sessionId, String uid) {
        return store.pendingInteractionRemainingMs(sessionId, uid);
    }

    public List<HitlToolApprovalVo> listPendingApprovals(String sessionId, String uid) {
        return store.listPendingApprovals(sessionId, uid, id -> true);
    }

    public List<HitlAskCardVo> listPendingAsks(String sessionId, String uid) {
        return store.listPendingAsks(sessionId, uid, id -> true);
    }

    public List<HitlAskCardVo> listPendingAsksForSession(String sessionId) {
        return store.listPendingAsks(sessionId, null, id -> true);
    }

    public List<HitlPlanCardVo> listPendingPlans(String sessionId, String uid) {
        return store.listPendingPlans(sessionId, uid, id -> true);
    }

    public List<HitlPlanCardVo> listPendingPlansForSession(String sessionId) {
        return store.listPendingPlans(sessionId, null, id -> true);
    }
}
