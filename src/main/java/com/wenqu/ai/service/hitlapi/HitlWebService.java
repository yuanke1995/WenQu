package com.wenqu.ai.service.hitlapi;

import com.wenqu.ai.agent.hitl.AskAnswerText;
import com.wenqu.ai.agent.hitl.HitlDecisionService;
import com.wenqu.ai.agentx.FrameworkSessions;
import com.wenqu.ai.dto.HitlApprovalRequest;
import com.wenqu.ai.dto.HitlAskRequest;
import com.wenqu.ai.dto.HitlPlanApprovalRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.ChatService;
import com.wenqu.ai.service.ToolSpillService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/** 人在回路裁决与恢复、工具外溢读回、会话事件账本。 */
@Service
@RequiredArgsConstructor
public class HitlWebService {
    private final ChatService chatService;
    private final HitlDecisionService hitl;
    private final FrameworkSessions frameworkSessions;
    private final ToolSpillService toolSpillService;

    public ResultJson resolveToolApproval(String approvalId, HitlApprovalRequest body) {
        boolean approved = body != null && Boolean.TRUE.equals(body.getApproved());
        String scope = body == null || body.getScope() == null ? null : String.valueOf(body.getScope());
        String reason = body == null || body.getReason() == null ? null : String.valueOf(body.getReason());
        boolean ok = respondApproval(approvalId, approved, scope, approved ? null : reason);
        if (!ok) {
            return approvalFailure(approvalId);
        }
        List<String> autoResolved = autoResolved(approvalId, approved, scope);
        if (!autoResolved.isEmpty()) {
            return ResultJson.ok(Map.of("msg", approved ? "已批准" : "已拒绝", "autoResolved", autoResolved));
        }
        return ResultJson.ok(approved ? "已批准" : "已拒绝");
    }

    private boolean respondApproval(String approvalId, boolean approved, String scope, String reason) {
        return frameworkSessions.respond(approvalId, approved, reason, scope)
                || hitl.resolveApproval(approvalId, approved, RequestUser.uid());
    }

    private List<String> autoResolved(String approvalId, boolean approved, String scope) {
        if (!approved || !"session".equals(scope)) {
            return List.of();
        }
        return frameworkSessions.resolveSiblingsAfterSessionGrant(approvalId);
    }

    private ResultJson approvalFailure(String approvalId) {
        var rec = hitl.getApproval(approvalId, RequestUser.uid());
        if (rec != null && "PENDING".equals(rec.getStatus())) {
            return ResultJson.error("这一步还在执行上一步，请稍后再点一次（卡片仍有效）");
        }
        return ResultJson.error("审批请求不存在或已失效（可能已超时）");
    }

    public ResultJson listPendingToolApprovals(String sessionId) {
        return ResultJson.ok(Map.of("items", markFrameworkLive(
                hitl.listPendingApprovals(sessionId, RequestUser.uid()), frameworkSessions)));
    }

    public static List<Map<String, Object>> markFrameworkLive(List<Map<String, Object>> items,
                                                              FrameworkSessions frameworkSessions) {
        if (items == null) {
            return List.of();
        }
        for (Map<String, Object> item : items) {
            Object id = item.get("approvalId") != null ? item.get("approvalId")
                    : (item.get("askId") != null ? item.get("askId") : item.get("planApprovalId"));
            if (id != null && frameworkSessions.isLive(String.valueOf(id))) {
                item.put("live", true);
            }
        }
        return items;
    }

    public ResultJson getToolApproval(String approvalId) {
        return ResultJson.ok(hitl.getApproval(approvalId, RequestUser.uid()));
    }

    public ResultJson answerAgentAsk(String askId, HitlAskRequest body) {
        boolean ignore = body != null && Boolean.TRUE.equals(body.getIgnore());
        String uid = RequestUser.uid();
        List<String> answers = answers(body);
        if (!ignore && frameworkSessions.respondAsk(askId, frameworkAskText(answers))) {
            return ResultJson.ok("已提交");
        }
        boolean ok = ignore ? hitl.resolveAskIgnore(askId, uid) : hitl.resolveAsk(askId, answers, uid);
        if (ok) {
            return ResultJson.ok(ignore ? "已忽略，智能体将自行判断" : "已提交");
        }
        if (!ignore && hitl.closeContinuedAsk(askId, uid, answers)) {
            return ResultJson.ok(Map.of("continued", true, "msg", "已提交，答案将作为用户消息送达"));
        }
        return ResultJson.error("提问已结束，这次作答没能送达智能体");
    }

    public ResultJson listPendingAsks(String sessionId) {
        return ResultJson.ok(Map.of("items", markFrameworkLive(
                hitl.listPendingAsks(sessionId, RequestUser.uid()), frameworkSessions)));
    }

    public ResultJson getToolOutput(String spillId, Integer offset, Integer limit, Integer line, Integer lines) {
        String uid = RequestUser.uid();
        Map<String, Object> out = line != null && line > 0
                ? toolSpillService.readLines(spillId, uid, line, lines == null ? 0 : lines)
                : toolSpillService.read(spillId, uid, offset == null || offset < 0 ? 0 : offset,
                        limit == null ? 0 : limit);
        if (out == null) {
            return ResultJson.error("这份原文不存在、已被清理（超保留期或超每人配额），或不属于你");
        }
        return ResultJson.ok(out);
    }

    public ResultJson searchToolOutput(String spillId, String q) {
        Map<String, Object> out = toolSpillService.search(spillId, RequestUser.uid(), q);
        if (out == null) {
            return ResultJson.error("这份原文不存在、已被清理，或不属于你（关键字不能为空）");
        }
        return ResultJson.ok(out);
    }

    public ResultJson listSessionEvents(String sessionId, Integer turns, String turn) {
        return ResultJson.ok(chatService.listSessionEvents(sessionId, RequestUser.uid(), turns, turn));
    }

    public ResultJson resolvePlanApproval(String planApprovalId, HitlPlanApprovalRequest body) {
        PlanVerdict verdict = PlanVerdict.of(body);
        if (frameworkSessions.respondPlanApproval(planApprovalId, verdict.approved(),
                verdict.frameworkReason(), verdict.frameworkOutcome())) {
            return ResultJson.ok(verdict.approved() ? "已批准" : "已退回");
        }
        boolean ok = hitl.resolvePlanApproval(planApprovalId, verdict.approved(), verdict.plan(),
                verdict.revise(), verdict.supersede(), RequestUser.uid());
        if (!ok) {
            return ResultJson.error("计划已处理或已失效（可能已超时）");
        }
        return ResultJson.ok(verdict.userMessage());
    }

    public ResultJson listPendingPlans(String sessionId) {
        return ResultJson.ok(Map.of("items", markFrameworkLive(
                hitl.listPendingPlans(sessionId, RequestUser.uid()), frameworkSessions)));
    }

    private static List<String> answers(HitlAskRequest body) {
        if (body == null || body.getAnswers() == null) {
            return List.of();
        }
        return body.getAnswers().stream().filter(x -> x != null).map(String::valueOf).toList();
    }

    private static String frameworkAskText(List<String> answers) {
        return AskAnswerText.toModelText(answers);
    }

    private record PlanVerdict(boolean approved, boolean revise, boolean supersede, String plan,
                               String frameworkReason, String frameworkOutcome, String userMessage) {
        private static final String SUPERSEDE_FALLBACK_REASON = "用户带着意见继续对话，本版计划作废";

        static PlanVerdict of(HitlPlanApprovalRequest body) {
            boolean approved = body != null && Boolean.TRUE.equals(body.getApproved());
            boolean revise = body != null && Boolean.TRUE.equals(body.getRevise());
            boolean supersede = body != null && Boolean.TRUE.equals(body.getSupersede());
            Object raw = body == null ? null : body.getPlan();
            String plan = raw == null ? null : String.valueOf(raw);
            return new PlanVerdict(approved, revise, supersede, plan,
                    frameworkReason(approved, revise, supersede, plan),
                    frameworkOutcome(approved, revise, supersede),
                    userMessage(approved, revise, supersede));
        }

        private static String frameworkReason(boolean approved, boolean revise, boolean supersede, String plan) {
            if (revise) {
                return plan;
            }
            if (supersede) {
                return plan == null || plan.isBlank() ? SUPERSEDE_FALLBACK_REASON : plan;
            }
            return approved ? null : "用户拒绝了这版计划";
        }

        private static String frameworkOutcome(boolean approved, boolean revise, boolean supersede) {
            if (approved) {
                return "approve";
            }
            if (supersede) {
                return "supersede";
            }
            if (revise) {
                return "revise";
            }
            return "reject";
        }

        private static String userMessage(boolean approved, boolean revise, boolean supersede) {
            if (supersede) {
                return "本版计划已作废（继续对话见新计划）";
            }
            if (revise) {
                return "已按你的意见修改计划";
            }
            return approved ? "已批准，按计划执行" : "已取消本轮";
        }
    }
}
