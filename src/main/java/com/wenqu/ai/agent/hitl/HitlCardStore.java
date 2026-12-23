package com.wenqu.ai.agent.hitl;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.agent.tool.ToolRegistry;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.model.ToolApproval;
import com.wenqu.ai.service.chat.SessionLiveHub;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.vo.hitl.HitlApprovalRecordVo;
import com.wenqu.ai.vo.hitl.HitlAskCardVo;
import com.wenqu.ai.vo.hitl.HitlPlanCardVo;
import com.wenqu.ai.vo.hitl.HitlPlanVersionVo;
import com.wenqu.ai.vo.hitl.HitlToolApprovalVo;
import lombok.extern.slf4j.Slf4j;

/**
 * 人在回路三张卡（工具审批 / askUser 提问 / 执行计划）的唯一持久化读写口。
 * <p>卡片本体以 {@code c_ai_tool_approval} 行为唯一真相源：落 PENDING、按 CAS 落终态、
 * 恢复列表与版本链查询、死卡清理。唤醒句柄只在框架会话（{@code AgentSession}）上，这里不再保存
 * 任何内存等待 future——旧阻塞引擎的三张内存挂起表已随单一引擎收敛退役。
 */
@Slf4j
@Component
public class HitlCardStore {

    private static final String TOOL_ASK = "askUser";
    private static final String TOOL_PLAN = "planApproval";

    private final ToolApprovalMapper toolApprovalMapper;
    private final ToolRegistry toolRegistry;
    private final HitlTimeouts timeouts;
    private final SessionLiveHub sessionLiveHub;
    private final SessionService sessionService;

    public HitlCardStore(ConfigService configService,
                         ToolApprovalMapper toolApprovalMapper,
                         ToolRegistry toolRegistry,
                         SessionLiveHub sessionLiveHub,
                         SessionService sessionService) {
        this.toolApprovalMapper = toolApprovalMapper;
        this.toolRegistry = toolRegistry;
        this.timeouts = new HitlTimeouts(configService);
        this.sessionLiveHub = sessionLiveHub;
        this.sessionService = sessionService;
    }

    /** 框架待办登记载荷：归属链（id/会话/用户/轮次/父链）+ 工具名与题面 + 「为什么问」。 */
    public record FrameworkPending(String id, String sessionId, String userId, String turnId,
                                   String toolName, String requestArgs,
                                   String parentSessionId, String parentTurnId, String reason) {
    }

    // ==================== 写入：登记 / 状态迁移 ====================

    /**
     * 为框架待办落一条记录（卡片本体，刷新/换设备可经恢复端点取回）。
     * <p>刻意只做「落这一行」：等待与接续执行归框架会话，这里只要持久化与审计形状。
     * 已存在同 id 就返回 false（幂等：待办每轮会被复查多次，重复 insert 会撞主键）。
     *
     * @param toolName 确认类填工具名；提问类填 {@code askUser}；计划卡填 {@code planApproval}
     */
    public boolean recordPending(FrameworkPending p) {
        if (p.id() == null || p.id().isBlank()) {
            return false;
        }
        try {
            if (toolApprovalMapper.selectById(p.id()) != null) {
                return false;
            }
            ToolApproval rec = new ToolApproval();
            rec.setId(p.id());
            rec.setSessionId(p.sessionId());
            rec.setUserId(p.userId());
            rec.setTurnId(p.turnId());
            rec.setParentSessionId(p.parentSessionId());
            rec.setParentTurnId(p.parentTurnId());
            rec.setToolName(p.toolName());
            rec.setStatus("PENDING");
            rec.setRequestArgs(storedRequestArgs(p.toolName(), p.requestArgs(), p.reason()));
            rec.setCreatedAt(LocalDateTime.now());
            toolApprovalMapper.insert(rec);
            notifyPendingChanged(p.sessionId(), p.id(), "opened");
            return true;
        } catch (DuplicateKeyException dup) {
            // 并发两个跟随者同时宣布同一张卡：先落库的那个负责发帧，这里明确回「已存在」
            return false;
        } catch (Exception e) {
            // 落库失败不阻塞本轮，但刷新后这张卡取不回——帧照发，用户当场仍能处理
            log.warn("[AGENTX] 框架待办落库失败（不阻塞本轮，但刷新后这张卡取不回）: {}", e.getMessage());
            return true;
        }
    }

    /** 计划卡整份计划都在 request_args 里，给更宽额度；其余审批 2000；reason 包一层外壳。 */
    private static String storedRequestArgs(String toolName, String requestArgs, String reason) {
        int argCap = TOOL_PLAN.equals(toolName) ? 16000 : 2000;
        String stored = requestArgs == null ? "" : requestArgs;
        if (stored.length() > argCap) {
            stored = stored.substring(0, argCap);
        }
        // 先截 args 再包外壳：从中间截断 JSON 会让恢复侧的解析直接失败
        if (reason != null && !reason.isBlank()) {
            JSONObject wrapped = new JSONObject();
            wrapped.put("approvalReason", reason);
            wrapped.put("args", stored);
            stored = wrapped.toJSONString();
        }
        return stored;
    }

    /**
     * 状态迁移的唯一写口：只有当前状态等于 {@code expectStatus} 才落 {@code newStatus}。
     * <p>投递成功后的终态、框架超时/叫停与恢复端点的死卡收口都走这里，禁止「先写终态再投递」。
     *
     * @param answer 非空时一并写入 answer 列（用户答案 / 裁决理由 / 计划稿）；null 或空白不改该列
     * @return true = 本次确实更新了一行（幂等：已终态或状态不符返回 false）
     */
    public boolean transition(String id, String expectStatus, String newStatus, String answer) {
        if (id == null || id.isBlank() || !legalTransition(expectStatus, newStatus)) {
            return false;
        }
        try {
            boolean withAnswer = answer != null && !answer.isBlank();
            LambdaUpdateWrapper<ToolApproval> w = new LambdaUpdateWrapper<ToolApproval>()
                    .eq(ToolApproval::getId, id)
                    .eq(ToolApproval::getStatus, expectStatus)
                    .set(ToolApproval::getStatus, newStatus)
                    .set(ToolApproval::getResolvedAt, LocalDateTime.now());
            if (withAnswer) {
                w.set(ToolApproval::getAnswer, answer);
            }
            if (toolApprovalMapper.update(null, w) <= 0) {
                return false;
            }
            ToolApproval rec = toolApprovalMapper.selectById(id);
            notifyPendingChanged(rec == null ? null : rec.getSessionId(), id, "resolved");
            return true;
        } catch (Exception e) {
            log.warn("[HITL] 卡片状态迁移失败 id={} {}→{}: {}", id, expectStatus, newStatus, e.getMessage());
            return false;
        }
    }

    /** 状态机唯一口径：只允许 PENDING 进任意终态；CONTINUED 只允许收尾成 ANSWERED。 */
    static boolean legalTransition(String from, String to) {
        if ("PENDING".equals(from)) {
            return true;
        }
        return "CONTINUED".equals(from) && "ANSWERED".equals(to);
    }

    /**
     * 提问卡前台等待到点：落 {@code CONTINUED}——不是终态，卡片仍可答（resolvedAt 留空）。
     */
    public boolean markContinued(String id, String notice) {
        if (id == null || id.isBlank()) {
            return false;
        }
        try {
            return toolApprovalMapper.update(null, new LambdaUpdateWrapper<ToolApproval>()
                    .eq(ToolApproval::getId, id)
                    .eq(ToolApproval::getStatus, "PENDING")
                    .set(ToolApproval::getStatus, "CONTINUED")
                    .set(ToolApproval::getAnswer, notice)) > 0;
        } catch (Exception e) {
            log.warn("[ASK] 提问转 CONTINUED 落库失败: {}", e.getMessage());
            return false;
        }
    }

    /** 迟到作答：把 {@code CONTINUED} 那张卡收尾（答案只入审计，模型侧由客户端作为用户消息送出）。 */
    public boolean closeContinued(String id, String answersJson) {
        return transition(id, "CONTINUED", "ANSWERED", answersJson);
    }

    /**
     * 恢复列表就地收口：把「卡片还在、却已无人可接」的 PENDING 行统一落终态。
     * 只认 PENDING，已裁决/CONTINUED 的行不会被覆盖。
     */
    public int markPendingTerminal(Collection<String> ids, String status) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
        try {
            return toolApprovalMapper.update(null, new LambdaUpdateWrapper<ToolApproval>()
                    .in(ToolApproval::getId, ids)
                    .eq(ToolApproval::getStatus, "PENDING")
                    .set(ToolApproval::getStatus, status)
                    .set(ToolApproval::getResolvedAt, LocalDateTime.now()));
        } catch (Exception e) {
            log.warn("[HITL] 孤儿待办收口失败 ids={}: {}", ids.size(), e.getMessage());
            return 0;
        }
    }

    // ==================== 查询：单条 / 归属 ====================

    /** 按 ID 取那条待办记录（框架恢复路径要用）。不存在返回 null。 */
    public ToolApproval findApproval(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        try {
            return toolApprovalMapper.selectById(id);
        } catch (Exception e) {
            log.debug("[AGENTX] 查待办记录失败: {}", e.getMessage());
            return null;
        }
    }

    /** 从通知恢复卡：按 id 取记录（仅本人可查；不存在/非本人返回 null）。 */
    public ToolApproval getApproval(String approvalId, String uid) {
        if (approvalId == null || approvalId.isBlank()) {
            return null;
        }
        try {
            ToolApproval rec = toolApprovalMapper.selectById(approvalId);
            if (rec == null || rec.getUserId() == null || !rec.getUserId().equals(uid)) {
                return null;
            }
            return rec;
        } catch (Exception e) {
            log.warn("[TOOL] 恢复审批查询失败 approvalId={}: {}", approvalId, e.getMessage());
            return null;
        }
    }

    /** 同 {@link #getApproval} 的对外视图（深链恢复端点用，不把实体交给 Controller）。 */
    public HitlApprovalRecordVo getApprovalView(String approvalId, String uid) {
        ToolApproval rec = getApproval(approvalId, uid);
        if (rec == null) {
            return null;
        }
        return new HitlApprovalRecordVo(rec.getId(), rec.getSessionId(), rec.getUserId(), rec.getTurnId(),
                rec.getParentSessionId(), rec.getParentTurnId(), rec.getToolName(), rec.getStatus(),
                rec.getRequestArgs(), rec.getAnswer(), rec.getCreatedAt(), rec.getResolvedAt());
    }

    /**
     * 工具审批的 request_args 两种形状都认：{@code {approvalReason, args}} 的包装（带理由的卡）
     * 或裸 args（旧记录、提问卡与计划卡不走这里）。
     *
     * @return {@code [args, reason]}；裸 args 的 reason 为空串，解析失败原样当 args（不吞内容）
     */
    public static String[] splitApprovalRequestArgs(String stored) {
        String args = stored == null ? "" : stored;
        if (!args.stripLeading().startsWith("{")) {
            return new String[]{args, ""};
        }
        try {
            JSONObject obj = JSON.parseObject(args);
            if (obj != null && obj.containsKey("approvalReason")) {
                return new String[]{
                        obj.getString("args") == null ? "" : obj.getString("args"),
                        obj.getString("approvalReason") == null ? "" : obj.getString("approvalReason")};
            }
        } catch (Exception ignored) {
            // 包装被截断/不是合法 JSON：按裸 args 展示，至少命令还在
        }
        return new String[]{args, ""};
    }

    /**
     * 计划批准记录是它那一轮里的第几版（从 1 起）：同一轮内退回重出会落多条 planApproval。
     */
    public int planVersionOf(String planApprovalId) {
        ToolApproval rec = findApproval(planApprovalId);
        if (rec == null || rec.getTurnId() == null || rec.getTurnId().isBlank()
                || rec.getSessionId() == null || rec.getSessionId().isBlank()) {
            return 1;
        }
        try {
            List<ToolApproval> rows = toolApprovalMapper.selectList(
                    new LambdaQueryWrapper<ToolApproval>()
                            .eq(ToolApproval::getSessionId, rec.getSessionId())
                            .eq(ToolApproval::getTurnId, rec.getTurnId())
                            .eq(ToolApproval::getToolName, TOOL_PLAN)
                            .orderByAsc(ToolApproval::getCreatedAt)
                            .orderByAsc(ToolApproval::getId));
            for (int i = 0; i < rows.size(); i++) {
                if (planApprovalId.equals(rows.get(i).getId())) {
                    return i + 1;
                }
            }
        } catch (Exception e) {
            log.debug("[PLAN] 统计计划版本失败: {}", e.getMessage());
        }
        return 1;
    }

    /** 从落库 request_args 还原模型原稿计划（批准未带编辑稿时回退用）。 */
    public String parsePlanDraft(String argsJson) {
        try {
            JSONObject args = JSON.parseObject(argsJson);
            return args == null ? "" : (args.getString("plan") == null ? "" : args.getString("plan"));
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 同一根会话下、同一把工具仍挂着的其它审批卡（用于「本次会话都允许」时一并放行）。
     */
    public List<ToolApproval> pendingSameToolUnderRoot(String rootSessionId, String toolName,
                                                       String uid, String excludeId) {
        if (rootSessionId == null || rootSessionId.isBlank()
                || toolName == null || toolName.isBlank()) {
            return List.of();
        }
        try {
            return toolApprovalMapper.selectList(new LambdaQueryWrapper<ToolApproval>()
                    .eq(ToolApproval::getStatus, "PENDING")
                    .eq(ToolApproval::getUserId, uid)
                    .eq(ToolApproval::getToolName, toolName)
                    .ne(excludeId != null && !excludeId.isBlank(), ToolApproval::getId, excludeId)
                    .and(w -> w.eq(ToolApproval::getSessionId, rootSessionId)
                            .or().eq(ToolApproval::getParentSessionId, rootSessionId)));
        } catch (Exception e) {
            log.debug("[AGENTX] 列同工具待办失败（按空集处理）: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 这条会话还挂着的交互里，最长的一档还剩多少毫秒（0=没有）。分支轮超时判断用。
     */
    public long pendingInteractionRemainingMs(String sessionId, String uid) {
        if (sessionId == null || sessionId.isBlank()) {
            return 0L;
        }
        long now = System.currentTimeMillis();
        long max = 0L;
        try {
            LambdaQueryWrapper<ToolApproval> q = new LambdaQueryWrapper<ToolApproval>()
                    .eq(ToolApproval::getSessionId, sessionId)
                    .eq(ToolApproval::getStatus, "PENDING");
            if (uid != null && !uid.isBlank()) {
                q.eq(ToolApproval::getUserId, uid);
            }
            for (ToolApproval rec : toolApprovalMapper.selectList(q)) {
                long window = switch (rec.getToolName() == null ? "" : rec.getToolName()) {
                    case TOOL_ASK -> timeouts.askTimeoutMs();
                    case TOOL_PLAN -> timeouts.planTimeoutMs();
                    default -> timeouts.approvalTimeoutMs();
                };
                long created = createdMs(rec);
                long remain = created > 0 ? Math.max(0L, created + window - now) : window;
                if (remain > max) {
                    max = remain;
                }
            }
        } catch (Exception e) {
            log.warn("[TOOL] 查询会话待交互剩余预算失败 session={}: {}", sessionId, e.getMessage());
        }
        return max;
    }

    // ==================== 查询：恢复列表（live 由调用方按框架句柄判定） ====================

    /**
     * 待批准的工具执行审批列表：按会话取本人名下仍是 PENDING 的审批记录（排除提问卡与计划卡）。
     *
     * @param isLive 唤醒句柄存活判据（框架仍持有该卡的会话实例）
     */
    public List<HitlToolApprovalVo> listPendingApprovals(String sessionId, String uid,
                                                         Predicate<String> isLive) {
        List<HitlToolApprovalVo> out = new ArrayList<>();
        if (sessionId == null || sessionId.isBlank() || uid == null || uid.isBlank()) {
            return out;
        }
        long window = timeouts.approvalTimeoutMs();
        try {
            List<ToolApproval> rows = toolApprovalMapper.selectList(
                    new LambdaQueryWrapper<ToolApproval>()
                            // 父会话也要能取回子助手分支上翻的卡：两条来源取并集，其余条件照旧
                            .and(w -> w.eq(ToolApproval::getSessionId, sessionId)
                                    .or().eq(ToolApproval::getParentSessionId, sessionId))
                            .eq(ToolApproval::getUserId, uid)
                            .eq(ToolApproval::getStatus, "PENDING")
                            .notIn(ToolApproval::getToolName, TOOL_ASK, TOOL_PLAN)
                            .orderByAsc(ToolApproval::getCreatedAt));
            for (ToolApproval rec : rows) {
                HitlToolApprovalVo row = pendingApprovalRow(rec, window, isLive);
                if (row != null) {
                    out.add(row);
                }
                if (out.size() >= 5) {
                    break; // 一步只挂一张卡，5 条纯属防御
                }
            }
        } catch (Exception e) {
            log.warn("[TOOL] 待批准审批查询失败 session={}: {}", sessionId, e.getMessage());
        }
        return out;
    }

    private HitlToolApprovalVo pendingApprovalRow(ToolApproval rec, long window, Predicate<String> isLive) {
        long createdMs = createdMs(rec);
        // 审批窗口只有 120s（比提问/计划短得多）：过期就别再重建一张点了没反应的卡
        long remaining = createdMs > 0 ? Math.max(0L, createdMs + window - System.currentTimeMillis()) : window;
        if (remaining <= 0) {
            return null;
        }
        // request_args 可能是「args + 为什么问」的包装，两种形状都认
        String[] parts = splitApprovalRequestArgs(rec.getRequestArgs());
        // 展示名与实时审批卡同源（注册中心）
        Map<String, Object> display = new LinkedHashMap<>();
        toolRegistry.putDisplayFields(display, rec.getToolName());
        return new HitlToolApprovalVo(
                rec.getId(),
                // 归属轮次：分支卡挂回**父轮**气泡（本表 turn_id 记的是子轮）
                rec.getParentTurnId() != null && !rec.getParentTurnId().isBlank()
                        ? rec.getParentTurnId()
                        : (rec.getTurnId() == null ? "" : rec.getTurnId()),
                rec.getParentSessionId(),
                rec.getToolName(),
                display.get("label") == null ? null : String.valueOf(display.get("label")),
                display.get("hint") == null ? null : String.valueOf(display.get("hint")),
                parts[0],
                parts[1].isBlank() ? null : parts[1],
                window,
                remaining,
                createdMs,
                isLive.test(rec.getId()));
    }

    /**
     * 待答提问列表：按会话取仍是 PENDING 的 askUser 记录（uid 为空=只按会话查，游客侧用）。
     */
    public List<HitlAskCardVo> listPendingAsks(String sessionId, String uid, Predicate<String> isLive) {
        List<HitlAskCardVo> out = new ArrayList<>();
        if (sessionId == null || sessionId.isBlank()) {
            return out;
        }
        long window = timeouts.askTimeoutMs();
        try {
            LambdaQueryWrapper<ToolApproval> q = new LambdaQueryWrapper<ToolApproval>()
                    .eq(ToolApproval::getSessionId, sessionId)
                    .eq(ToolApproval::getToolName, TOOL_ASK)
                    // CONTINUED = 前台等待已结束但问题仍可答（DSH 的同名状态）：一样要能取回来作答
                    .in(ToolApproval::getStatus, "PENDING", "CONTINUED")
                    .orderByAsc(ToolApproval::getCreatedAt);
            if (uid != null && !uid.isBlank()) {
                q.eq(ToolApproval::getUserId, uid);
            }
            for (ToolApproval rec : toolApprovalMapper.selectList(q)) {
                HitlAskCardVo card = pendingAskCard(rec, window, isLive);
                if (card != null) {
                    out.add(card);
                }
                if (out.size() >= 10) {
                    break; // 一卡最多 6 问、一轮最多 3 卡，10 条封顶纯属防御
                }
            }
        } catch (Exception e) {
            log.warn("[ASK] 待答提问查询失败 session={}: {}", sessionId, e.getMessage());
        }
        return out;
    }

    private HitlAskCardVo pendingAskCard(ToolApproval rec, long window, Predicate<String> isLive) {
        List<HitlAskCards.QItem> qs = HitlAskCards.parseQuestions(rec.getRequestArgs());
        if (qs.isEmpty()) {
            return null;
        }
        boolean continued = "CONTINUED".equals(rec.getStatus());
        long createdMs = createdMs(rec);
        long remaining = continued ? 0L
                : (createdMs > 0 ? Math.max(0L, createdMs + window - System.currentTimeMillis()) : window);
        return new HitlAskCardVo(
                rec.getId(),
                // 归属轮次：恢复出来的卡片要挂回它自己那一轮的气泡（NULL=补列前的存量）
                rec.getTurnId() == null ? "" : rec.getTurnId(),
                HitlAskCards.questionsPayload(qs),
                window,
                remaining,
                createdMs,
                // 已过期但还没被超时路径收尾：不再当作可答卡片重建
                !continued && remaining <= 0,
                continued,
                // CONTINUED 卡答了照样有人接：答案作为一条用户消息 steer 进会话
                continued || isLive.test(rec.getId()));
    }

    /**
     * 待批准计划卡列表（uid 为空=只按会话查，游客侧用）。
     * 版本链：自最新记录往前直到遇到终态（APPROVED/REJECTED/TIMEOUT）；链尾必须是 PENDING 才重建。
     */
    public List<HitlPlanCardVo> listPendingPlans(String sessionId, String uid, Predicate<String> isLive) {
        List<HitlPlanCardVo> out = new ArrayList<>();
        if (sessionId == null || sessionId.isBlank()) {
            return out;
        }
        long window = timeouts.planTimeoutMs();
        try {
            List<ToolApproval> rows = loadPlanRows(sessionId, uid);
            if (rows.isEmpty()) {
                return out;
            }
            // 必须先判空再取 last：getLast() 对空链抛 NoSuchElementException（message 为 null）
            LinkedList<ToolApproval> chain = buildPlanChain(rows);
            if (chain.isEmpty()) {
                return out;
            }
            ToolApproval last = chain.getLast();
            if (!"PENDING".equals(last.getStatus())) {
                return out;
            }
            long createdMs = createdMs(last);
            long remaining = createdMs > 0 ? Math.max(0L, createdMs + window - System.currentTimeMillis()) : window;
            if (remaining <= 0) {
                return out;
            }
            List<HitlPlanVersionVo> versions = buildPlanVersions(chain);
            if (versions.isEmpty()) {
                return out;
            }
            PlanLineage lineage = parseLineage(last.getRequestArgs());
            out.add(new HitlPlanCardVo(
                    last.getId(),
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
                    isLive.test(last.getId())));
        } catch (Exception e) {
            log.warn("[PLAN] 待批准计划查询失败 session={}: {}", sessionId, e.getMessage());
        }
        return out;
    }

    private List<ToolApproval> loadPlanRows(String sessionId, String uid) {
        LambdaQueryWrapper<ToolApproval> q = new LambdaQueryWrapper<ToolApproval>()
                .eq(ToolApproval::getSessionId, sessionId)
                .eq(ToolApproval::getToolName, TOOL_PLAN)
                .orderByDesc(ToolApproval::getCreatedAt)
                .last("LIMIT 30");
        if (uid != null && !uid.isBlank()) {
            q.eq(ToolApproval::getUserId, uid);
        }
        return toolApprovalMapper.selectList(q);
    }

    private static LinkedList<ToolApproval> buildPlanChain(List<ToolApproval> rows) {
        LinkedList<ToolApproval> chain = new LinkedList<>();
        for (ToolApproval rec : rows) {
            String s = rec.getStatus();
            if ("PENDING".equals(s) || "REVISED".equals(s)) {
                chain.addFirst(rec);
            } else {
                break;
            }
        }
        return chain;
    }

    private List<HitlPlanVersionVo> buildPlanVersions(LinkedList<ToolApproval> chain) {
        List<HitlPlanVersionVo> versions = new ArrayList<>();
        String producedBy = "";
        for (ToolApproval rec : chain) {
            String plan = parsePlanDraft(rec.getRequestArgs());
            if (plan.isBlank()) {
                continue;
            }
            versions.add(new HitlPlanVersionVo(plan, producedBy));
            producedBy = "REVISED".equals(rec.getStatus()) && rec.getAnswer() != null ? rec.getAnswer() : "";
        }
        return versions;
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

    // ==================== 清理 ====================

    /**
     * 启动期清理遗留 PENDING（进程重启后若框架也没接回，DB 中超时未裁决的记录置 TIMEOUT）。
     * <p><b>必须按卡种分窗口</b>：三张卡的等待预算差 5 倍（工具审批 120s，提问卡与计划卡各 10 分钟）。
     */
    public void purgeStaleApprovals() {
        try {
            long askSec = timeouts.askTimeoutMs() / 1000 + 5;
            long planSec = timeouts.planTimeoutMs() / 1000 + 5;
            long approvalSec = timeouts.approvalTimeoutMs() / 1000 + 5;
            purgeStale(TOOL_ASK, askSec);
            purgeStale(TOOL_PLAN, planSec);
            // 工具审批卡：明确排除上面两类，它们各有自己的窗口
            purgeStale(null, approvalSec);
        } catch (Exception e) {
            log.warn("[TOOL] 遗留审批清理失败（可忽略，下次启动重试）: {}", e.getMessage());
        }
    }

    private void purgeStale(String toolName, long windowSec) {
        try {
            LambdaUpdateWrapper<ToolApproval> q = new LambdaUpdateWrapper<ToolApproval>()
                    .eq(ToolApproval::getStatus, "PENDING")
                    .lt(ToolApproval::getCreatedAt, LocalDateTime.now().minusSeconds(windowSec))
                    .set(ToolApproval::getStatus, "TIMEOUT")
                    .set(ToolApproval::getResolvedAt, LocalDateTime.now());
            if (toolName == null) {
                q.notIn(ToolApproval::getToolName, TOOL_ASK, TOOL_PLAN);
            } else {
                q.eq(ToolApproval::getToolName, toolName);
            }
            toolApprovalMapper.update(null, q);
        } catch (Exception e) {
            log.warn("[TOOL] 遗留审批清理失败（可忽略，下次启动重试） card={}: {}", toolName, e.getMessage());
        }
    }

    private static long createdMs(ToolApproval rec) {
        return rec.getCreatedAt() == null ? 0L
                : rec.getCreatedAt().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    /**
     * 待确认变更推给根会话的长期订阅（团队任务面板/待确认横幅据此刷新，不再轮询）。
     * 只对团队成员会话或已开启团队的根会话发；普通会话不发，避免无意义流量。
     */
    private void notifyPendingChanged(String sessionId, String approvalId, String action) {
        if (sessionLiveHub == null || sessionService == null || sessionId == null || sessionId.isBlank()) {
            return;
        }
        try {
            Session s = sessionService.sessionById(sessionId);
            if (s == null) {
                return;
            }
            String root = s.getRootSessionId() == null || s.getRootSessionId().isBlank()
                    ? s.getId() : s.getRootSessionId();
            boolean teamSession = SessionService.KIND_TEAM.equals(s.getKind());
            if (!teamSession && !sessionService.isTeamEnabled(root)) {
                return;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("approvalId", approvalId);
            m.put("sessionId", sessionId);
            m.put("rootSessionId", root);
            m.put("action", action);
            sessionLiveHub.publish(root, "team_pending", JSON.toJSONString(m));
        } catch (Exception e) {
            log.debug("[TEAM] 待确认事件推送失败 session={}: {}", sessionId, e.toString());
        }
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
