package com.wenqu.ai.service.openrun;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.agent.hitl.AskAnswerText;
import com.wenqu.ai.agent.hitl.HitlCardService;
import com.wenqu.ai.agent.hitl.HitlOutcome;
import com.wenqu.ai.agent.hitl.PlanDecision;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.model.Artifact;
import com.wenqu.ai.model.OpenRun;
import com.wenqu.ai.vo.protocol.OpenRunApprovalVo;
import com.wenqu.ai.vo.protocol.OpenRunArtifactVo;
import com.wenqu.ai.vo.protocol.OpenRunArtifactsVo;
import com.wenqu.ai.vo.protocol.OpenRunSteerVo;
import com.wenqu.ai.vo.protocol.OpenRunStopVo;
import com.wenqu.ai.model.ToolApproval;
import com.wenqu.ai.service.agents.ArtifactService;
import com.wenqu.ai.service.retrieval.ImageUrlSigner;
import com.wenqu.ai.util.PreviewTypes;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * v1 run 的控制面：审批 / 产物 / 插话 / 停止（A1 第二批）。
 *
 * <p><b>全部复用现有实现，不复制第二条引擎</b>：审批照 {@code ChatHitlController} 的三段顺序
 * （框架待办优先 → 旧人在回路回退 → CONTINUED 收尾），插话/停止直接调 {@code ChatRunRuntime}，
 * 产物走 {@code ArtifactService.listBySession} + {@code ImageUrlSigner}。跨副本不用另造总线
 * 分支：{@code FrameworkSessions.respond*} 内部已有 {@code routeAnswerElsewhere}，是带 5s 回执
 * 的审批专用通道，比 stop 那条 fire-and-forget 总线更贴合。</p>
 *
 * <p><b>runId 不是 turnId</b>：v1 的 runId 是对外独立句柄，框架轮次另有 turnId，两者不经映射。
 * 所以这里一律「mustOwn(runId) → sessionId」再向下寻卡/寻活轮/查产物；审批卡还要额外校验
 * 归属会话与产生时刻，避免复用会话时裁到上一轮的卡。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RunControlService {

    /** 统一的 decision 枚举；原生三个端点各用布尔组合，v1 收敛成一个字段 */
    private static final Set<String> DECISIONS = Set.of(
            "approve", "reject", "revise", "supersede", "answer", "ignore");
    private static final int STEER_MAX_CHARS = 800;

    private final OpenRunService openRunService;
    private final HitlCardService cards;
    private final ChatRunRuntime chatRunRuntime;
    private final ArtifactService artifactService;
    private final ImageUrlSigner imageUrlSigner;
    private final RunEventReplay replay;

    // ==================== 审批 ====================

    /**
     * 提交一张审批卡。请求体：{@code approvalId}（来自 approval.required 事件）、
     * {@code decision}、按类型可选的 {@code reason / scope / plan / answers[]}。
     */
    public OpenRunApprovalVo approve(String uid, String runId, Map<String, Object> body) {
        Map<String, Object> b = body == null ? Map.of() : body;
        OpenRun row = openRunService.mustOwn(uid, runId);
        String approvalId = str(b.get("approvalId"));
        if (approvalId.isBlank()) {
            throw new BizException(400, "approvalId 必填（见 approval.required 事件的 approvalId）");
        }
        String decision = str(b.get("decision"));
        if (!DECISIONS.contains(decision)) {
            throw new BizException(400, "decision 只支持 approve / reject / revise / supersede / answer / ignore");
        }
        ToolApproval card = cards.getApproval(approvalId, uid);
        if (card == null){ throw new BizException(404, "审批卡不存在或已失效"); }
        assertCardBelongsToRun(card, row);

        String tool = card.getToolName() == null ? "" : card.getToolName();
        boolean plan = "planApproval".equals(tool);
        boolean ask = "askUser".equals(tool);
        validateDecision(decision, plan, ask);

        HitlOutcome outcome = resolveDecision(b, approvalId, decision, uid, new DecisionKind(plan, ask));
        if (!resolved(outcome, ask)) {
            throwNotResolved(outcome);
        }
        String kind = kindOf(plan, ask);
        log.info("[OPEN-RUN] 审批 run={} card={} kind={} decision={}", runId, approvalId,
                kind, decision);
        List<String> autoResolved = null;
        if (!ask && !plan && "approve".equals(decision) && "session".equals(str(b.get("scope")))) {
            autoResolved = cards.resolveSiblingsAfterSessionGrant(approvalId);
        }
        return new OpenRunApprovalVo(runId, approvalId, kind, decision, true, autoResolved);
    }

    private static void validateDecision(String decision, boolean plan, boolean ask) {
        if (ask && !Set.of("answer", "ignore").contains(decision)) {
            throw new BizException(400, "提问卡只支持 decision=answer（带 answers[]）或 ignore");
        }
        if (plan && !Set.of("approve", "reject", "revise", "supersede").contains(decision)) {
            throw new BizException(400, "计划卡只支持 approve / reject / revise / supersede");
        }
        if (!plan && !ask && !Set.of("approve", "reject").contains(decision)) {
            throw new BizException(400, "工具审批卡只支持 approve / reject");
        }
    }

    /** 审批卡类型标记（计划卡 / 提问卡）。 */
    private record DecisionKind(boolean plan, boolean ask) {
    }

    private HitlOutcome resolveDecision(Map<String, Object> b, String approvalId, String decision,
                                        String uid, DecisionKind kind) {
        if (kind.ask()) {
            return resolveAsk(b, approvalId, decision, uid);
        }
        if (kind.plan()) {
            return resolvePlan(b, approvalId, decision, uid);
        }
        return resolveTool(b, approvalId, decision, uid);
    }

    private HitlOutcome resolveAsk(Map<String, Object> b, String approvalId, String decision, String uid) {
        List<String> answers = AskAnswerText.answersFromBody(b);
        HitlCardService.AskDecision d = "ignore".equals(decision)
                ? HitlCardService.AskDecision.ignore() : HitlCardService.AskDecision.answer(answers);
        return cards.resolveAsk(approvalId, d, uid);
    }

    private HitlOutcome resolvePlan(Map<String, Object> b, String approvalId, String decision, String uid) {
        boolean approved = "approve".equals(decision);
        boolean revise = "revise".equals(decision);
        boolean supersede = "supersede".equals(decision);
        PlanDecision verdict = PlanDecision.of(approved, revise, supersede, str(b.get("plan")));
        return cards.resolvePlan(approvalId, verdict, uid);
    }

    private HitlOutcome resolveTool(Map<String, Object> b, String approvalId, String decision, String uid) {
        boolean approved = "approve".equals(decision);
        String reason = str(b.get("reason"));
        String scope = str(b.get("scope"));
        return cards.resolveApproval(approvalId, approved, approved ? null : reason,
                "session".equals(scope), uid);
    }

    private static boolean resolved(HitlOutcome outcome, boolean ask) {
        return outcome == HitlOutcome.DELIVERED || (ask && outcome == HitlOutcome.LATE_ANSWER);
    }

    private void throwNotResolved(HitlOutcome outcome) {
        if (outcome == HitlOutcome.BUSY_RETRY) {
            throw new BizException(409, "这一步还在执行上一步，卡片仍有效，请稍后重试");
        }
        throw new BizException(409, "审批卡已处理或已失效（可能已超时）");
    }

    private static String kindOf(boolean plan, boolean ask) {
        return plan ? "plan_approval" : (ask ? "ask_user" : "tool_approval");
    }

    /** 卡片必须属于这次 run 的会话，且不能在 run 创建之前（复用会话时别裁到上一轮的卡） */
    private static void assertCardBelongsToRun(ToolApproval card, OpenRun row) {
        if (card.getSessionId() == null || !card.getSessionId().equals(row.getSessionId())) {
            throw new BizException(404, "审批卡不属于这次运行");
        }
        LocalDateTime born = card.getCreatedAt();
        LocalDateTime runAt = row.getCreateTime();
        // 2 秒容差：两处都是 LocalDateTime.now()，跨秒边界不该把本轮的卡误判成历史卡
        if (born != null && runAt != null && born.isBefore(runAt.minusSeconds(2))) {
            throw new BizException(404, "审批卡不属于这次运行");
        }
    }

    /** 作答文本的单一真源：见 {@link com.wenqu.ai.agent.hitl.AskAnswerText}（原先此处复写了一份） */
    // ==================== 产物 ====================

    /** 只回本次 run 之后、归属本会话的可下载产物；签名 URL 当场换发（1 小时） */
    public OpenRunArtifactsVo artifacts(String uid, String runId) {
        OpenRun row = openRunService.mustOwn(uid, runId);
        List<Artifact> list = artifactService.listBySession(uid, row.getSessionId(), row.getCreateTime());
        List<OpenRunArtifactVo> items = new ArrayList<>();
        for (Artifact a : list) {
            if (a.getObjectKey() == null || a.getObjectKey().isBlank()){ continue; }
            items.add(new OpenRunArtifactVo(a.getId(),
                    a.getDisplayName() == null || a.getDisplayName().isBlank()
                            ? a.getFilename() : a.getDisplayName(),
                    a.getFilename(), PreviewTypes.artifactKindOf(a.getExt()),
                    PreviewTypes.kindOf(a.getExt()), a.getExt(), a.getSize(),
                    a.getCreateTime() == null ? null : a.getCreateTime().toString(),
                    imageUrlSigner.signUrl("/ai/" + a.getObjectKey()),
                    ConfigDefaults.IMAGES_AUTH_EXPIRE_SECONDS));
        }
        return new OpenRunArtifactsVo(runId, items.size(), items);
    }

    // ==================== 插话 / 停止 ====================

    /** 运行中插话；v1 只接纯文本（图片/附件走内容形态，不在 run 契约里） */
    public OpenRunSteerVo steer(String uid, String runId, String text) {
        OpenRun row = openRunService.mustOwn(uid, runId);
        if (text == null || text.isBlank()){ throw new BizException(400, "text 必填"); }
        if (text.length() > STEER_MAX_CHARS) {
            throw new BizException(400, "text 最长 " + STEER_MAX_CHARS + " 字");
        }
        // 收集型通道不登记运行总线，steerActor 会回落 TurnRegistry.handle——ChatService 对它同样注册了把手
        String messageId = chatRunRuntime.steerTurn(row.getSessionId(), uid, text,
                Collections.emptyList(), Collections.emptyList());
        return new OpenRunSteerVo(runId, messageId != null, messageId == null ? "" : messageId);
    }

    /**
     * 停止：幂等（无在跑轮返回 stopped=false）。原生 stopTurn 不发 SSE 帧，这里打一个短标记，
     * 让投影层在随后到达的 done 上把终态收成 stopped 而不是 succeeded。
     */
    public OpenRunStopVo stop(String uid, String runId) {
        OpenRun row = openRunService.mustOwn(uid, runId);
        boolean stopped = chatRunRuntime.stopTurn(row.getSessionId(), uid);
        if (stopped){ replay.markStopped(runId); }
        // 即时状态：终态要等引擎的 done 帧，由 events / GET /runs/{id} 反映
        return new OpenRunStopVo(runId, stopped, openRunService.mustOwn(uid, runId).getStatus());
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }
}
