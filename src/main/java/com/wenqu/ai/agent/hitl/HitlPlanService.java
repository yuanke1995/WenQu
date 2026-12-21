package com.wenqu.ai.agent.hitl;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.model.ToolApproval;
import com.wenqu.ai.vo.hitl.HitlPlanCardVo;
import com.wenqu.ai.vo.hitl.HitlPlanVersionVo;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * 执行计划批准卡：挂起/裁决/待批计划卡恢复（含版本链与血缘重建）。
 * 从 {@link HitlDecisionService} 拆出。
 */
@Slf4j
class HitlPlanService {

    private static final int ANSWER_MAX = 8000;

    private final ToolApprovalMapper toolApprovalMapper;
    private final HitlPendingRegistry registry;
    private final HitlTimeouts timeouts;
    private final HitlApprovalStore approvalStore;

    HitlPlanService(ToolApprovalMapper toolApprovalMapper, HitlPendingRegistry registry,
                    HitlTimeouts timeouts, HitlApprovalStore approvalStore) {
        this.toolApprovalMapper = toolApprovalMapper;
        this.registry = registry;
        this.timeouts = timeouts;
        this.approvalStore = approvalStore;
    }

    long planTimeoutMs() {
        return timeouts.planTimeoutMs();
    }

    /** 挂起一张执行计划批准卡：本版计划文本存 request_args，批准稿/修改意见存 answer。 */
    HitlDecisionService.WaitHandle<HitlDecisionService.PlanDecision> openPlan(String planApprovalId,
            String sessionId, String userId, String turnId, String planDraft) {
        CompletableFuture<HitlDecisionService.PlanDecision> future = new CompletableFuture<>();
        try {
            ToolApproval rec = new ToolApproval();
            rec.setId(planApprovalId);
            rec.setSessionId(sessionId);
            rec.setUserId(userId);
            rec.setTurnId(turnId);
            rec.setToolName("planApproval");
            rec.setStatus("PENDING");
            rec.setRequestArgs(JSON.toJSONString(Map.of("plan", planDraft)));
            rec.setCreatedAt(LocalDateTime.now());
            toolApprovalMapper.insert(rec);
        } catch (Exception e) {
            log.warn("[PLAN] 计划记录落库失败（不阻塞计划流程）: {}", e.getMessage());
        }
        registry.pendingPlans.put(planApprovalId, new HitlPendingRegistry.PendingPlan(sessionId, userId, future));
        return new HitlDecisionService.WaitHandle<>(registry.pendingPlans, planApprovalId, future);
    }

    /** 从落库 request_args 还原模型原稿计划（批准未带编辑稿时回退用） */
    String parsePlanDraft(String argsJson) {
        try {
            JSONObject args = JSON.parseObject(argsJson);
            return args == null ? "" : (args.getString("plan") == null ? "" : args.getString("plan"));
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 用户裁决执行计划（计划模式）：仅发起本轮问答的用户本人可裁决（uid 比对，与工具审批同口径）。
     * revise=true 为退回重出（plan=用户的修改意见/改稿，同一轮内模型产出下一版，可反复）；
     * supersede=true 为「继续对话」（用户带着修改意见继续对话，本版作废，新一轮按意见重做计划）；
     * approved=false 为拒绝（整轮终止）；approved=true 时 plan 为用户（可能编辑过的）批准版计划，
     * 空串回落模型原稿。返回 false 表示裁决没能送达（记录不存在/非本人/已收尾/句柄随进程重启消失）。
     */
    boolean resolvePlanApproval(HitlDecisionService.PlanDecisionInput d) {
        String planApprovalId = d.planApprovalId();
        if (planApprovalId == null || planApprovalId.isBlank()){ return false; }
        ToolApproval rec = findPendingPlanRecord(planApprovalId, d.uid());
        if (rec == null){ return false; }
        HitlPendingRegistry.PendingPlan p = registry.pendingPlans.get(planApprovalId);
        if (p == null) {
            // 唤醒句柄已不在（进程重启/多副本下那轮挂在别的实例）：终态照落，本轮无法续跑
            approvalStore.markApprovalResolved(planApprovalId,
                    d.approved() || d.revise() || d.supersede() ? "TIMEOUT" : "REJECTED", d.uid());
            log.info("[PLAN] 唤醒句柄已不在，本轮无法续跑: id={} session={}", planApprovalId, rec.getSessionId());
            return false;
        }
        if (!d.uid().equals(p.userId())){ return false; }
        return dispatchPlanDecision(planApprovalId, rec, d, p);
    }

    private ToolApproval findPendingPlanRecord(String planApprovalId, String uid) {
        ToolApproval rec = toolApprovalMapper.selectById(planApprovalId);
        if (rec == null || !"planApproval".equals(rec.getToolName())){ return null; }
        if (uid == null || !uid.equals(rec.getUserId())) {
            log.warn("[PLAN] 裁决人非本轮用户，拒绝: id={} by={}", planApprovalId, uid);
            return null;
        }
        if (!"PENDING".equals(rec.getStatus())){ return null; }// 已处理，幂等// 已处理，幂等
        return rec;
    }

    private boolean dispatchPlanDecision(String planApprovalId, ToolApproval rec,
                                         HitlDecisionService.PlanDecisionInput d,
                                         HitlPendingRegistry.PendingPlan p) {
        if (d.supersede()){ return handleSupersede(planApprovalId, rec, d.uid(), p); }
        if (d.revise()){ return handleRevise(planApprovalId, rec, d.uid(), d.plan(), p); }
        if (!d.approved()){ return handleReject(planApprovalId, d.uid(), p); }
        return handleApprove(planApprovalId, rec, d.uid(), d.plan(), p);
    }

    private boolean handleSupersede(String id, ToolApproval rec, String uid,
                                    HitlPendingRegistry.PendingPlan p) {
        // 用户带着修改意见继续对话：本版作废（不是「未批准」——内容没被否定，是提出了修改）。
        // 前端随后把那条意见作为用户消息发出，新一轮按意见产出修改后的计划
        approvalStore.markApprovalResolved(id, "SUPERSEDED", uid);
        log.info("[PLAN] 用户带着修改意见继续对话，本版计划作废: id={} session={}", id, rec.getSessionId());
        return p.future().complete(HitlDecisionService.PlanDecision.supersede());
    }

    private boolean handleRevise(String id, ToolApproval rec, String uid, String plan,
                                 HitlPendingRegistry.PendingPlan p) {
        String feedback = plan == null ? "" : plan.trim();
        if (feedback.isBlank()){ return false; }// 空意见不能退回（前端也会拦）// 空意见不能退回（前端也会拦）
        // 本版被用户的修改意见取代：意见留审计（answer 列与 askUser 同语义），状态记 REVISED
        try {
            toolApprovalMapper.update(null, new LambdaUpdateWrapper<ToolApproval>()
                    .eq(ToolApproval::getId, id)
                    .set(ToolApproval::getAnswer,
                            feedback.length() > ANSWER_MAX ? feedback.substring(0, ANSWER_MAX) : feedback));
        } catch (Exception e) {
            log.warn("[PLAN] 修改意见留审计失败（不阻塞退回）: {}", e.getMessage());
        }
        approvalStore.markApprovalResolved(id, "REVISED", uid);
        log.info("[PLAN] 用户要求修改计划，退回重出下一版: id={} session={} 意见 {} 字",
                id, rec.getSessionId(), feedback.length());
        return p.future().complete(HitlDecisionService.PlanDecision.revise(feedback));
    }

    private boolean handleReject(String id, String uid, HitlPendingRegistry.PendingPlan p) {
        approvalStore.markApprovalResolved(id, "REJECTED", uid);
        return p.future().complete(HitlDecisionService.PlanDecision.reject());
    }

    private boolean handleApprove(String id, ToolApproval rec, String uid, String plan,
                                  HitlPendingRegistry.PendingPlan p) {
        String finalPlan = plan == null || plan.isBlank()
                ? parsePlanDraft(rec.getRequestArgs()) : plan.trim();
        // 批准版计划留审计（answer 列与 askUser 同语义：用户最终确认的内容）
        try {
            toolApprovalMapper.update(null, new LambdaUpdateWrapper<ToolApproval>()
                    .eq(ToolApproval::getId, id)
                    .set(ToolApproval::getAnswer,
                            finalPlan.length() > ANSWER_MAX ? finalPlan.substring(0, ANSWER_MAX) : finalPlan));
        } catch (Exception e) {
            log.warn("[PLAN] 批准稿留审计失败（不阻塞批准）: {}", e.getMessage());
        }
        approvalStore.markApprovalResolved(id, "APPROVED", uid);
        log.info("[PLAN] 用户已批准执行计划: id={} session={} 编辑={}", id, rec.getSessionId(),
                plan != null && !plan.isBlank());
        return p.future().complete(HitlDecisionService.PlanDecision.approve(finalPlan));
    }

    /**
     * 待批准计划列表（卡片持久化后的恢复入口）：按会话取本人名下仍挂在「上一轮计划」上的记录，
     * 供前端在会话加载/切换、或点开计划通知进入会话时重建批准卡。
     * <p>版本链重建：自最新记录往前，直到遇到两版之间的终态（APPROVED/REJECTED/TIMEOUT）为止——
     * 这一串 PENDING/REVISED 就是本轮（同一轮内退回重出）的计划各版；链尾不是 PENDING 说明正在重出中，不重建。
     * 返回 items：最新一条（含 {@code planApprovalId/plan/timeoutMs/remainingMs/createdAt/expired/live}）
     * 加 {@code versions:[{plan,feedback}]} 版本链；{@code live=false} 表示唤醒句柄已不在
     * （进程重启/多副本），批准送不到模型，前端按「本轮已结束」提示。
     */
    List<HitlPlanCardVo> listPendingPlans(String sessionId, String uid) {
        if (uid == null || uid.isBlank()){ return new ArrayList<>(); }
        return queryPendingPlans(sessionId, uid);
    }

    /**
     * 按会话列待批计划卡，<b>不比对 user_id</b>。与 {@code listPendingAsksForSession} 同因：
     * 免登录分享链路的卡片行记的是发布者 uid，游客侧按 uid 过滤永远取不回卡片。
     * 调用方必须先自行确认会话归属（ShareController 走 assertOwned(sessionId, visitorUid)）。
     */
    List<HitlPlanCardVo> listPendingPlansForSession(String sessionId) {
        return queryPendingPlans(sessionId, null);
    }

    private List<HitlPlanCardVo> queryPendingPlans(String sessionId, String uid) {
        List<HitlPlanCardVo> out = new ArrayList<>();
        if (sessionId == null || sessionId.isBlank()){ return out; }
        long window = timeouts.planTimeoutMs();
        try {
            List<ToolApproval> rows = loadPlanRows(sessionId, uid);
            if (rows.isEmpty()){ return out; }
            // 自最新往前收集本轮版本链（PENDING/REVISED 继续、遇到终态即止）。
            // 最近一条已是终态（批准/取代/拒绝/超时，绝大多数会话进来看的就是这种情况）⇒ 链为空，
            // 没有待批计划可重建——必须先判空再取 last：getLast() 对空链抛 NoSuchElementException
            // （message 为 null），每次切进会话都会刷「待批准计划查询失败 …: null」的误导性警告
            LinkedList<ToolApproval> chain = buildChain(rows);
            if (chain.isEmpty()){ return out; }
            ToolApproval last = chain.getLast();
            // 链尾必须是 PENDING（可裁决）才重建；还是 REVISED = 正在按意见重出下一页，等它生成完再取
            if (!"PENDING".equals(last.getStatus())){ return out; }
            long createdMs = createdMs(last);
            long remaining = createdMs > 0 ? Math.max(0L, createdMs + window - System.currentTimeMillis()) : window;
            // 已过期但还没被超时路径收尾（收尾需要流水线线程醒一次）：不再当作可批卡片重建
            if (remaining <= 0){ return out; }
            // 各版 = 该版计划文本 + 产出该版的用户意见（前一版被 REVISED 时记在它的 answer 列；v1 无意见）
            List<HitlPlanVersionVo> versions = buildVersions(chain);
            if (versions.isEmpty()){ return out; }
            // 重新计划血缘：待批准的新计划也带来源，刷新后卡头的「调整自 vN」不必等批准落库才出现
            PlanLineage lineage = parseLineage(last.getRequestArgs());
            out.add(new HitlPlanCardVo(
                    last.getId(),
                    // 归属轮次：与提问卡、审批卡同一口径
                    last.getTurnId() == null ? "" : last.getTurnId(),
                    versions.get(versions.size() - 1).plan(),
                    versions,
                    lineage.baseId,
                    lineage.baseVersion,
                    lineage.baseDone,
                    lineage.baseTotal,
                    lineage.baseFailed,
                    window,
                    remaining,
                    createdMs,
                    false,
                    registry.pendingPlans.containsKey(last.getId())));
        } catch (Exception e) {
            log.warn("[PLAN] 待批准计划查询失败 session={}: {}", sessionId, e.getMessage());
        }
        return out;
    }

    private List<ToolApproval> loadPlanRows(String sessionId, String uid) {
        LambdaQueryWrapper<ToolApproval> q = new LambdaQueryWrapper<ToolApproval>()
                .eq(ToolApproval::getSessionId, sessionId)
                .eq(ToolApproval::getToolName, "planApproval")
                .orderByDesc(ToolApproval::getCreatedAt)
                .last("LIMIT 30");
        if (uid != null && !uid.isBlank()) {
            q.eq(ToolApproval::getUserId, uid);
        }
        return toolApprovalMapper.selectList(q);
    }

    private static LinkedList<ToolApproval> buildChain(List<ToolApproval> rows) {
        LinkedList<ToolApproval> chain = new LinkedList<>();
        for (ToolApproval rec : rows) {
            String s = rec.getStatus();
            if ("PENDING".equals(s) || "REVISED".equals(s)){ chain.addFirst(rec); }
            else { break; }
        }
        return chain;
    }

    private List<HitlPlanVersionVo> buildVersions(LinkedList<ToolApproval> chain) {
        List<HitlPlanVersionVo> versions = new ArrayList<>();
        String producedBy = "";
        for (ToolApproval rec : chain) {
            String plan = parsePlanDraft(rec.getRequestArgs());
            if (plan.isBlank()){ continue; }
            versions.add(new HitlPlanVersionVo(plan, producedBy));
            producedBy = "REVISED".equals(rec.getStatus()) && rec.getAnswer() != null ? rec.getAnswer() : "";
        }
        return versions;
    }

    private static long createdMs(ToolApproval rec) {
        return rec.getCreatedAt() == null ? 0L
                : rec.getCreatedAt().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    private static PlanLineage parseLineage(String requestArgs) {
        PlanLineage lineage = new PlanLineage();
        try {
            JSONObject args = JSON.parseObject(requestArgs);
            if (args != null && args.getString("planBaseId") != null) {
                lineage.baseId = args.getString("planBaseId");
                lineage.baseVersion = args.getIntValue("planBaseVersion");
                lineage.baseDone = args.getIntValue("planBaseDone");
                lineage.baseTotal = args.getIntValue("planBaseTotal");
                lineage.baseFailed = args.getIntValue("planBaseFailed");
            }
        } catch (Exception ignore) {
            // 老记录没有血缘字段/JSON 异常：按无血缘处理，不影响待批卡重建
        }
        return lineage;
    }

    /** 会话终止：把该会话挂着的计划卡落终态，返回写入条数 */
    int markPlansTerminal(String sessionId, String endReason) {
        int written = 0;
        for (var e : registry.pendingPlans.entrySet()) {
            if (!sessionId.equals(e.getValue().sessionId())){ continue; }
            if (approvalStore.markApprovalResolved(e.getKey(), endReason, e.getValue().userId())){ written++; }
        }
        return written;
    }

    /** 会话终止：解开该会话挂着的计划等待（按未批准） */
    void releasePlans(String sessionId) {
        registry.pendingPlans.entrySet().stream()
                .filter(e -> sessionId.equals(e.getValue().sessionId()))
                .forEach(e -> e.getValue().future().complete(HitlDecisionService.PlanDecision.reject()));
    }

    /** 计划血缘字段包 */
    private static final class PlanLineage {
        private String baseId;
        private Integer baseVersion;
        private Integer baseDone;
        private Integer baseTotal;
        private Integer baseFailed;
    }
}
