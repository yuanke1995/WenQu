package com.wenqu.ai.service.hitlapi;

import java.util.List;
import org.springframework.stereotype.Service;
import com.wenqu.ai.agent.hitl.HitlCardService;
import com.wenqu.ai.agent.hitl.HitlOutcome;
import com.wenqu.ai.agent.hitl.PlanDecision;
import com.wenqu.ai.dto.HitlApprovalRequest;
import com.wenqu.ai.dto.HitlAskRequest;
import com.wenqu.ai.dto.HitlPlanApprovalRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.agents.ToolSpillService;
import com.wenqu.ai.service.chat.ChatService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.hitl.HitlApprovalRecordVo;
import com.wenqu.ai.vo.hitl.HitlApprovalResultVo;
import com.wenqu.ai.vo.hitl.HitlAskAnswerResultVo;
import com.wenqu.ai.vo.hitl.HitlAskCardsVo;
import com.wenqu.ai.vo.hitl.HitlPlanCardsVo;
import com.wenqu.ai.vo.hitl.HitlSessionEventsVo;
import com.wenqu.ai.vo.hitl.HitlToolApprovalsVo;
import com.wenqu.ai.vo.hitl.HitlToolOutputLinesVo;
import com.wenqu.ai.vo.hitl.HitlToolOutputSearchVo;
import com.wenqu.ai.vo.hitl.HitlToolOutputVo;
import lombok.RequiredArgsConstructor;

/**
 * 登录端人在回路 HTTP 适配：裁决统一交给 {@link HitlCardService}，这里只做协议翻译与文案。
 */
@Service
@RequiredArgsConstructor
public class HitlWebService {
    private final ChatService chatService;
    private final HitlCardService cards;
    private final ToolSpillService toolSpillService;

    public ResultJson<HitlApprovalResultVo> resolveToolApproval(String approvalId, HitlApprovalRequest body) {
        boolean approved = body != null && Boolean.TRUE.equals(body.getApproved());
        String scope = body == null || body.getScope() == null ? null : String.valueOf(body.getScope());
        String reason = body == null || body.getReason() == null ? null : String.valueOf(body.getReason());
        boolean forSession = "session".equals(scope);
        HitlOutcome outcome = cards.resolveApproval(approvalId, approved, reason, forSession, RequestUser.uid());
        if (outcome != HitlOutcome.DELIVERED) {
            return approvalFailure(outcome);
        }
        List<String> autoResolved = approved && forSession
                ? cards.resolveSiblingsAfterSessionGrant(approvalId) : List.of();
        String msg = approved ? "已批准" : "已拒绝";
        return ResultJson.ok(new HitlApprovalResultVo(msg, autoResolved.isEmpty() ? null : autoResolved));
    }

    private ResultJson<HitlApprovalResultVo> approvalFailure(HitlOutcome outcome) {
        if (outcome == HitlOutcome.BUSY_RETRY) {
            return ResultJson.error("这一步还在执行上一步，请稍后再点一次（卡片仍有效）");
        }
        return ResultJson.error("审批请求不存在或已失效（可能已超时）");
    }

    public ResultJson<HitlToolApprovalsVo> listPendingToolApprovals(String sessionId) {
        return ResultJson.ok(new HitlToolApprovalsVo(
                cards.listPendingApprovals(sessionId, RequestUser.uid())));
    }

    public ResultJson<HitlApprovalRecordVo> getToolApproval(String approvalId) {
        return ResultJson.ok(cards.getApprovalView(approvalId, RequestUser.uid()));
    }

    public ResultJson<HitlAskAnswerResultVo> answerAgentAsk(String askId, HitlAskRequest body) {
        boolean ignore = body != null && Boolean.TRUE.equals(body.getIgnore());
        HitlCardService.AskDecision decision = ignore
                ? HitlCardService.AskDecision.ignore()
                : HitlCardService.AskDecision.answer(answers(body));
        HitlOutcome outcome = cards.resolveAsk(askId, decision, RequestUser.uid());
        return switch (outcome) {
            case DELIVERED -> ResultJson.ok(new HitlAskAnswerResultVo(null,
                    ignore ? "已忽略，智能体将自行判断" : "已提交"));
            case LATE_ANSWER -> ResultJson.ok(new HitlAskAnswerResultVo(true, "已提交，答案将作为用户消息送达"));
            case BUSY_RETRY -> ResultJson.error("这一步还在执行上一步，请稍后再点一次（卡片仍有效）");
            case FORBIDDEN, NOT_FOUND, GONE -> ResultJson.error("提问已结束，这次作答没能送达智能体");
        };
    }

    public ResultJson<HitlAskCardsVo> listPendingAsks(String sessionId) {
        return ResultJson.ok(new HitlAskCardsVo(cards.listPendingAsks(sessionId, RequestUser.uid())));
    }

    public ResultJson<?> getToolOutput(String spillId, Integer offset, Integer limit,
                                       Integer line, Integer lines) {
        if (line != null && line > 0) {
            HitlToolOutputLinesVo out = toolSpillService.readLines(spillId, RequestUser.uid(), line,
                    lines == null ? 0 : lines);
            if (out == null) {
                return ResultJson.error("这份原文不存在、已被清理（超保留期或超每人配额），或不属于你");
            }
            return ResultJson.ok(out);
        }
        HitlToolOutputVo out = toolSpillService.read(spillId, RequestUser.uid(),
                offset == null || offset < 0 ? 0 : offset, limit == null ? 0 : limit);
        if (out == null) {
            return ResultJson.error("这份原文不存在、已被清理（超保留期或超每人配额），或不属于你");
        }
        return ResultJson.ok(out);
    }

    public ResultJson<HitlToolOutputSearchVo> searchToolOutput(String spillId, String q) {
        HitlToolOutputSearchVo out = toolSpillService.search(spillId, RequestUser.uid(), q);
        if (out == null) {
            return ResultJson.error("这份原文不存在、已被清理，或不属于你（关键字不能为空）");
        }
        return ResultJson.ok(out);
    }

    public ResultJson<HitlSessionEventsVo> listSessionEvents(String sessionId, Integer turns, String turn) {
        return ResultJson.ok(chatService.listSessionEvents(sessionId, RequestUser.uid(), turns, turn));
    }

    public ResultJson<String> resolvePlanApproval(String planApprovalId, HitlPlanApprovalRequest body) {
        PlanDecision verdict = planDecisionOf(body);
        HitlOutcome outcome = cards.resolvePlan(planApprovalId, verdict, RequestUser.uid());
        if (outcome == HitlOutcome.DELIVERED) {
            return ResultJson.ok(verdict.userMessage());
        }
        if (outcome == HitlOutcome.BUSY_RETRY) {
            return ResultJson.error("这一步还在执行上一步，请稍后再点一次（卡片仍有效）");
        }
        return ResultJson.error("计划已处理或已失效（可能已超时）");
    }

    public ResultJson<HitlPlanCardsVo> listPendingPlans(String sessionId) {
        return ResultJson.ok(new HitlPlanCardsVo(cards.listPendingPlans(sessionId, RequestUser.uid())));
    }

    private static PlanDecision planDecisionOf(HitlPlanApprovalRequest body) {
        boolean approved = body != null && Boolean.TRUE.equals(body.getApproved());
        boolean revise = body != null && Boolean.TRUE.equals(body.getRevise());
        boolean supersede = body != null && Boolean.TRUE.equals(body.getSupersede());
        Object raw = body == null ? null : body.getPlan();
        return PlanDecision.of(approved, revise, supersede, raw == null ? null : String.valueOf(raw));
    }

    private static List<String> answers(HitlAskRequest body) {
        if (body == null || body.getAnswers() == null) {
            return List.of();
        }
        return body.getAnswers().stream().filter(x -> x != null).map(String::valueOf).toList();
    }
}
