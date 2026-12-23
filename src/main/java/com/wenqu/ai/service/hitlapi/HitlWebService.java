package com.wenqu.ai.service.hitlapi;

import java.util.List;
import org.springframework.stereotype.Service;
import com.wenqu.ai.agent.hitl.AskAnswerText;
import com.wenqu.ai.agent.hitl.HitlDecisionService;
import com.wenqu.ai.agentx.FrameworkSessions;
import com.wenqu.ai.dto.HitlApprovalRequest;
import com.wenqu.ai.dto.HitlAskRequest;
import com.wenqu.ai.dto.HitlPlanApprovalRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.chat.ChatService;
import com.wenqu.ai.service.agents.ToolSpillService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.hitl.HitlAskCardVo;
import com.wenqu.ai.vo.hitl.HitlAskCardsVo;
import com.wenqu.ai.vo.hitl.HitlPlanCardVo;
import com.wenqu.ai.vo.hitl.HitlPlanCardsVo;
import com.wenqu.ai.vo.hitl.HitlToolApprovalVo;
import com.wenqu.ai.vo.hitl.HitlApprovalRecordVo;
import com.wenqu.ai.vo.hitl.HitlApprovalResultVo;
import com.wenqu.ai.vo.hitl.HitlAskAnswerResultVo;
import com.wenqu.ai.vo.hitl.HitlSessionEventsVo;
import com.wenqu.ai.vo.hitl.HitlToolApprovalsVo;
import com.wenqu.ai.vo.hitl.HitlToolOutputLinesVo;
import com.wenqu.ai.vo.hitl.HitlToolOutputSearchVo;
import com.wenqu.ai.vo.hitl.HitlToolOutputVo;
import lombok.RequiredArgsConstructor;

/** 人在回路裁决与恢复、工具外溢读回、会话事件账本。 */
@Service
@RequiredArgsConstructor
public class HitlWebService {
    private final ChatService chatService;
    private final HitlDecisionService hitl;
    private final FrameworkSessions frameworkSessions;
    private final ToolSpillService toolSpillService;

    public ResultJson<HitlApprovalResultVo> resolveToolApproval(String approvalId, HitlApprovalRequest body) {
        boolean approved = body != null && Boolean.TRUE.equals(body.getApproved());
        String scope = body == null || body.getScope() == null ? null : String.valueOf(body.getScope());
        String reason = body == null || body.getReason() == null ? null : String.valueOf(body.getReason());
        boolean ok = respondApproval(approvalId, approved, scope, approved ? null : reason);
        if (!ok) {
            return approvalFailure(approvalId);
        }
        List<String> autoResolved = autoResolved(approvalId, approved, scope);
        String msg = approved ? "已批准" : "已拒绝";
        if (!autoResolved.isEmpty()) {
            return ResultJson.ok(new HitlApprovalResultVo(msg, autoResolved));
        }
        return ResultJson.ok(new HitlApprovalResultVo(msg, null));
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

    private ResultJson<HitlApprovalResultVo> approvalFailure(String approvalId) {
        var rec = hitl.getApproval(approvalId, RequestUser.uid());
        if (rec != null && "PENDING".equals(rec.getStatus())) {
            return ResultJson.error("这一步还在执行上一步，请稍后再点一次（卡片仍有效）");
        }
        return ResultJson.error("审批请求不存在或已失效（可能已超时）");
    }

    public ResultJson<HitlToolApprovalsVo> listPendingToolApprovals(String sessionId) {
        return ResultJson.ok(new HitlToolApprovalsVo(pruneDeadApprovals(withFrameworkLiveApprovals(
                hitl.listPendingApprovals(sessionId, RequestUser.uid()), frameworkSessions), hitl)));
    }

    /** 把「框架侧唤醒句柄还在」的卡片升级成 live=true（与本地内存句柄判定取并集）。 */
    public static List<HitlToolApprovalVo> withFrameworkLiveApprovals(List<HitlToolApprovalVo> items,
                                                             FrameworkSessions frameworkSessions) {
        if (items == null){ return List.of(); }
        return items.stream()
                .map(v -> !v.live() && frameworkSessions.isLive(v.approvalId())
                        ? new HitlToolApprovalVo(v.approvalId(), v.turnId(), v.parentSessionId(), v.tool(),
                                v.label(), v.hint(), v.args(), v.reason(), v.timeoutMs(), v.remainingMs(),
                                v.createdAt(), true)
                        : v)
                .toList();
    }

    /** 提问卡的同上口径。 */
    public static List<HitlAskCardVo> withFrameworkLiveAsks(List<HitlAskCardVo> items,
                                                        FrameworkSessions frameworkSessions) {
        if (items == null){ return List.of(); }
        return items.stream()
                .map(v -> !v.live() && frameworkSessions.isLive(v.askId())
                        ? new HitlAskCardVo(v.askId(), v.turnId(), v.questions(), v.timeoutMs(),
                                v.remainingMs(), v.createdAt(), v.expired(), v.continued(), true)
                        : v)
                .toList();
    }

    /** 计划卡的同上口径。 */
    public static List<HitlPlanCardVo> withFrameworkLivePlans(List<HitlPlanCardVo> items,
                                                         FrameworkSessions frameworkSessions) {
        if (items == null){ return List.of(); }
        return items.stream()
                .map(v -> !v.live() && frameworkSessions.isLive(v.planApprovalId())
                        ? new HitlPlanCardVo(v.planApprovalId(), v.turnId(), v.plan(), v.versions(),
                                v.planBaseId(), v.planBaseVersion(), v.planBaseDone(), v.planBaseTotal(),
                                v.planBaseFailed(), v.timeoutMs(), v.remainingMs(), v.createdAt(),
                                v.expired(), true)
                        : v)
                .toList();
    }

    /**
     * 恢复列表收口：live=false 表示没有任何进程还持有唤醒句柄（重启/异常中断/别的实例也没有），
     * 卡片注定送不到——就地按 DB 落终态并剔除，不让孤儿行每次加载都回来告警。
     */
    public static List<HitlAskCardVo> pruneDeadAsks(List<HitlAskCardVo> items, HitlDecisionService hitl) {
        if (items == null){ return List.of(); }
        List<String> dead = items.stream().filter(v -> !v.live()).map(HitlAskCardVo::askId).toList();
        if (dead.isEmpty()){ return items; }
        hitl.markPendingTerminal(dead, "INTERRUPTED");
        return items.stream().filter(HitlAskCardVo::live).toList();
    }

    /** 计划卡恢复列表的同上收口。 */
    public static List<HitlPlanCardVo> pruneDeadPlans(List<HitlPlanCardVo> items, HitlDecisionService hitl) {
        if (items == null){ return List.of(); }
        List<String> dead = items.stream().filter(v -> !v.live()).map(HitlPlanCardVo::planApprovalId).toList();
        if (dead.isEmpty()){ return items; }
        hitl.markPendingTerminal(dead, "INTERRUPTED");
        return items.stream().filter(HitlPlanCardVo::live).toList();
    }

    /** 工具审批卡恢复列表的同上收口。 */
    public static List<HitlToolApprovalVo> pruneDeadApprovals(List<HitlToolApprovalVo> items,
                                                             HitlDecisionService hitl) {
        if (items == null){ return List.of(); }
        List<String> dead = items.stream().filter(v -> !v.live()).map(HitlToolApprovalVo::approvalId).toList();
        if (dead.isEmpty()){ return items; }
        hitl.markPendingTerminal(dead, "INTERRUPTED");
        return items.stream().filter(HitlToolApprovalVo::live).toList();
    }

    public ResultJson<HitlApprovalRecordVo> getToolApproval(String approvalId) {
        return ResultJson.ok(hitl.getApprovalView(approvalId, RequestUser.uid()));
    }

    public ResultJson<HitlAskAnswerResultVo> answerAgentAsk(String askId, HitlAskRequest body) {
        boolean ignore = body != null && Boolean.TRUE.equals(body.getIgnore());
        String uid = RequestUser.uid();
        List<String> answers = answers(body);
        if (!ignore && frameworkSessions.respondAsk(askId, frameworkAskText(answers))) {
            return ResultJson.ok(new HitlAskAnswerResultVo(null, "已提交"));
        }
        boolean ok = ignore ? hitl.resolveAskIgnore(askId, uid) : hitl.resolveAsk(askId, answers, uid);
        if (ok) {
            return ResultJson.ok(new HitlAskAnswerResultVo(null,
                    ignore ? "已忽略，智能体将自行判断" : "已提交"));
        }
        if (!ignore && hitl.closeContinuedAsk(askId, uid, answers)) {
            return ResultJson.ok(new HitlAskAnswerResultVo(true, "已提交，答案将作为用户消息送达"));
        }
        return ResultJson.error("提问已结束，这次作答没能送达智能体");
    }

    public ResultJson<HitlAskCardsVo> listPendingAsks(String sessionId) {
        return ResultJson.ok(new HitlAskCardsVo(pruneDeadAsks(withFrameworkLiveAsks(
                hitl.listPendingAsks(sessionId, RequestUser.uid()), frameworkSessions), hitl)));
    }

    public ResultJson<?> getToolOutput(String spillId, Integer offset, Integer limit,
                                       Integer line, Integer lines) {
        String uid = RequestUser.uid();
        if (line != null && line > 0) {
            HitlToolOutputLinesVo out = toolSpillService.readLines(spillId, uid, line, lines == null ? 0 : lines);
            if (out == null) {
                return ResultJson.error("这份原文不存在、已被清理（超保留期或超每人配额），或不属于你");
            }
            return ResultJson.ok(out);
        }
        HitlToolOutputVo out = toolSpillService.read(spillId, uid,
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
        PlanVerdict verdict = PlanVerdict.of(body);
        if (frameworkSessions.respondPlanApproval(planApprovalId, verdict.approved(),
                verdict.frameworkReason(), verdict.frameworkOutcome())) {
            return ResultJson.ok(verdict.approved() ? "已批准" : "已退回");
        }
        boolean ok = hitl.resolvePlanApproval(new HitlDecisionService.PlanDecisionInput(
                planApprovalId, verdict.approved(), verdict.plan(),
                verdict.revise(), verdict.supersede(), RequestUser.uid()));
        if (!ok) {
            return ResultJson.error("计划已处理或已失效（可能已超时）");
        }
        return ResultJson.ok(verdict.userMessage());
    }

    public ResultJson<HitlPlanCardsVo> listPendingPlans(String sessionId) {
        return ResultJson.ok(new HitlPlanCardsVo(pruneDeadPlans(withFrameworkLivePlans(
                hitl.listPendingPlans(sessionId, RequestUser.uid()), frameworkSessions), hitl)));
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
