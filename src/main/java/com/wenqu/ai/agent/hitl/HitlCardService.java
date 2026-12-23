package com.wenqu.ai.agent.hitl;

import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.agentx.FrameworkSessions;
import com.wenqu.ai.model.ToolApproval;
import com.wenqu.ai.vo.hitl.HitlApprovalRecordVo;
import com.wenqu.ai.vo.hitl.HitlAskCardVo;
import com.wenqu.ai.vo.hitl.HitlPlanCardVo;
import com.wenqu.ai.vo.hitl.HitlToolApprovalVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 人在回路裁决的唯一入口（DSH {@code ctx.approval} 同思路）：登录端、游客分享、开放运行 v1
 * 三处入口只按 {@link HitlOutcome} 翻译协议与文案，不再各自判断「该走哪条通道」。
 * <p>卡片真相源在 {@code c_ai_tool_approval}（{@link HitlCardStore}），唯一唤醒句柄在框架会话
 * （{@link FrameworkSessions}）。裁决顺序固定：
 * <ol>
 *   <li>查卡并校验归属与卡种；</li>
 *   <li>按状态分流：CONTINUED 只接受迟到作答并收尾；终态幂等回 GONE；</li>
 *   <li>PENDING 交给框架投递（本副本 / 跨副本 / 重启接回都由框架内部处理）；</li>
 *   <li>仅 DELIVERED 才由框架落终态；BUSY 不改任何状态；无主孤儿行收口为 INTERRUPTED 并回 GONE。</li>
 * </ol>
 * 任何失败路径都不会顺手把仍在等人工的卡写成终态。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HitlCardService {

    private final HitlCardStore store;
    private final FrameworkSessions framework;

    /** 提问卡的裁决：作答（答案数组）或忽略（不代答）。 */
    public record AskDecision(boolean ignored, List<String> answers) {

        public static AskDecision answer(List<String> answers) {
            return new AskDecision(false, answers == null ? List.of() : answers);
        }

        public static AskDecision ignore() {
            return new AskDecision(true, List.of());
        }
    }

    @PostConstruct
    public void purgeStaleApprovals() {
        store.purgeStaleApprovals();
    }

    // ==================== 裁决 ====================

    /** 裁决提问卡：作答 / 忽略（与超时同语义：不替用户选）。 */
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
        return mapDelivery(askId, framework.respondAsk(askId, text));
    }

    private HitlOutcome closeLateAnswer(String askId, AskDecision decision) {
        // 迟到卡不提供忽略（与前端隐藏忽略按钮同口径）：已结束前台等待，忽略无处生效
        if (decision.ignored()) {
            return HitlOutcome.GONE;
        }
        return store.closeContinued(askId, JSON.toJSONString(decision.answers()))
                ? HitlOutcome.LATE_ANSWER : HitlOutcome.GONE;
    }

    /** 裁决工具执行审批：允许 / 拒绝，可选「本次会话都允许」。 */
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
        return mapDelivery(approvalId,
                framework.respond(approvalId, approved, approved ? null : reason, forSession ? "session" : null));
    }

    /** 裁决执行计划卡：批准 / 修订退回 / 拒绝 / 继续对话（本版作废）。 */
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
        return mapDelivery(planApprovalId, framework.respondPlanApproval(planApprovalId,
                decision.approved(), decision.reason(), decision.outcome()));
    }

    private static boolean isTalkCard(String toolName) {
        return "askUser".equals(toolName) || "planApproval".equals(toolName);
    }

    private HitlOutcome mapDelivery(String cardId, HitlDelivery delivery) {
        if (delivery == HitlDelivery.DELIVERED) {
            return HitlOutcome.DELIVERED;
        }
        if (delivery == HitlDelivery.BUSY) {
            return HitlOutcome.BUSY_RETRY;
        }
        // 行仍 PENDING 但框架已无唤醒句柄（进程丢失/旧残留）：就地收口，避免永远留在恢复列表
        store.markPendingTerminal(List.of(cardId), "INTERRUPTED");
        log.info("[HITL] 卡片已无唤醒句柄，落 INTERRUPTED: id={}", cardId);
        return HitlOutcome.GONE;
    }

    /** 「本次会话都允许」后把同工具仍挂着的其它卡一并批准（框架侧批量放行）。 */
    public List<String> resolveSiblingsAfterSessionGrant(String approvalId) {
        return framework.resolveSiblingsAfterSessionGrant(approvalId);
    }

    // ==================== 恢复 / 查询 ====================

    /** 按 ID 取卡片记录（供入口做会话归属校验等，不用于裁决路由）。 */
    public ToolApproval findCard(String id) {
        return store.findApproval(id);
    }

    /** 本人名下的卡片记录；不存在或非本人返回 null。 */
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
        List<HitlToolApprovalVo> items = store.listPendingApprovals(sessionId, uid, framework::isLive);
        return pruneDead(items, HitlToolApprovalVo::live, HitlToolApprovalVo::approvalId);
    }

    /** 登录端待答提问（按本人 uid）；live 以框架句柄为准，无人可接的卡就地收口并剔除。 */
    public List<HitlAskCardVo> listPendingAsks(String sessionId, String uid) {
        return pruneDeadAsks(store.listPendingAsks(sessionId, uid, framework::isLive));
    }

    /** 游客分享端：按会话取待答提问（行记的是发布者 uid，调用方须先校验会话归属）。 */
    public List<HitlAskCardVo> listPendingAsksForSession(String sessionId) {
        return pruneDeadAsks(store.listPendingAsks(sessionId, null, framework::isLive));
    }

    private List<HitlAskCardVo> pruneDeadAsks(List<HitlAskCardVo> items) {
        return pruneDead(items, HitlAskCardVo::live, HitlAskCardVo::askId);
    }

    public List<HitlPlanCardVo> listPendingPlans(String sessionId, String uid) {
        List<HitlPlanCardVo> items = store.listPendingPlans(sessionId, uid, framework::isLive);
        return pruneDead(items, HitlPlanCardVo::live, HitlPlanCardVo::planApprovalId);
    }

    /** 游客分享端：按会话取待批计划（行记的是发布者 uid，调用方须先校验会话归属）。 */
    public List<HitlPlanCardVo> listPendingPlansForSession(String sessionId) {
        List<HitlPlanCardVo> items = store.listPendingPlans(sessionId, null, framework::isLive);
        return pruneDead(items, HitlPlanCardVo::live, HitlPlanCardVo::planApprovalId);
    }

    /**
     * 恢复列表收口：live=false 表示没有任何进程还持有唤醒句柄，卡片注定送不到——
     * 就地按 DB 落终态（INTERRUPTED，只动仍 PENDING 的行）并剔除，不让孤儿行每次加载都回来告警。
     */
    private <T> List<T> pruneDead(List<T> items, Predicate<T> live, Function<T, String> id) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        List<String> dead = items.stream().filter(v -> !live.test(v)).map(id).toList();
        if (!dead.isEmpty()) {
            store.markPendingTerminal(dead, "INTERRUPTED");
        }
        return items.stream().filter(live).toList();
    }
}
