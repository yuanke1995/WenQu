package com.wenqu.ai.agent.hitl;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.springframework.dao.DuplicateKeyException;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.agent.tool.ToolRegistry;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.model.ToolApproval;
import com.wenqu.ai.service.chat.SessionLiveHub;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.vo.hitl.HitlApprovalRecordVo;
import com.wenqu.ai.vo.hitl.HitlToolApprovalVo;
import lombok.extern.slf4j.Slf4j;

/**
 * 工具审批卡与框架待办的持久化读写：落 PENDING、框架待办登记/收尾、审批裁决、恢复查询与过期清理。
 * 从 {@link HitlDecisionService} 拆出；内存唤醒句柄仍登记在 {@link HitlPendingRegistry}。
 */
@Slf4j
class HitlApprovalStore {

    private final ToolApprovalMapper toolApprovalMapper;
    private final ToolRegistry toolRegistry;
    private final HitlPendingRegistry registry;
    private final HitlTimeouts timeouts;
    private final SessionLiveHub sessionLiveHub;
    private final SessionService sessionService;

    HitlApprovalStore(ToolApprovalMapper toolApprovalMapper, ToolRegistry toolRegistry,
                      HitlPendingRegistry registry, HitlTimeouts timeouts,
                      SessionLiveHub sessionLiveHub, SessionService sessionService) {
        this.toolApprovalMapper = toolApprovalMapper;
        this.toolRegistry = toolRegistry;
        this.registry = registry;
        this.timeouts = timeouts;
        this.sessionLiveHub = sessionLiveHub;
        this.sessionService = sessionService;
    }

    long approvalTimeoutMs() {
        return timeouts.approvalTimeoutMs();
    }

    /**
     * 挂起一张工具执行审批：落 PENDING 记录（审计与跨设备恢复的权威源）+ 登记唤醒句柄。
     * <p>落库失败只警告不阻塞——卡片看不见时用户无法裁决，但那根线程仍会在超时后自己收尾；
     * 反过来若因为审计写不进就不等，用户侧表现是「工具莫名其妙跑了」，更糟。
     */
    HitlDecisionService.WaitHandle<Boolean> openApproval(HitlDecisionService.ApprovalOpen open) {
        String approvalId = open.approvalId();
        String sessionId = open.sessionId();
        String userId = open.userId();
        String turnId = open.turnId();
        String toolName = open.toolName();
        String toolInput = open.toolInput();
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        try {
            ToolApproval rec = new ToolApproval();
            rec.setId(approvalId);
            rec.setSessionId(sessionId);
            rec.setUserId(userId);
            rec.setTurnId(turnId);
            rec.setToolName(toolName);
            rec.setStatus("PENDING");
            String argsSummary = toolInput == null ? ""
                    : (toolInput.length() > 2000 ? toolInput.substring(0, 2000) : toolInput);
            rec.setRequestArgs(argsSummary);
            rec.setCreatedAt(LocalDateTime.now());
            toolApprovalMapper.insert(rec);
        } catch (Exception e) {
            log.warn("[TOOL] 审批记录落库失败（不阻塞审批流程）: {}", e.getMessage());
        }
        registry.pendingApprovals.put(approvalId,
                new HitlPendingRegistry.PendingApproval(sessionId, userId, toolName, future));
        notifyPendingChanged(sessionId, approvalId, "opened");
        return new HitlDecisionService.WaitHandle<>(registry.pendingApprovals, approvalId, future);
    }

    /**
     * 为<b>框架引擎</b>的待办落一条同表记录：卡片要能在刷新/换设备后经
     * {@code /tool-approval/pending}、{@code /ask-user/pending}、{@code /plan-approval/pending} 取回。
     * <p>刻意只做「落这一行」：不建 future、不注册内存唤醒句柄——框架那侧的等待与接续执行归
     * {@code AgentSession}（pending/respond 是一等公民），这里要的只是同一份持久化与审计形状。
     * <p>已存在同 id 就原样返回（幂等：待办每轮会被复查多次，重复 insert 会撞主键）。
     *
     * @param toolName 确认类填工具名；提问类填 {@code askUser}；计划卡填 {@code planApproval}
     */
    boolean recordFrameworkPending(HitlDecisionService.FrameworkPending p) {
        String id = p.id();
        String sessionId = p.sessionId();
        String userId = p.userId();
        String turnId = p.turnId();
        String toolName = p.toolName();
        String requestArgs = p.requestArgs();
        String parentSessionId = p.parentSessionId();
        String parentTurnId = p.parentTurnId();
        String reason = p.reason();
        if (id == null || id.isBlank()){ return false; }
        try {
            if (toolApprovalMapper.selectById(id) != null){ return false; }
            ToolApproval rec = new ToolApproval();
            rec.setId(id);
            rec.setSessionId(sessionId);
            rec.setUserId(userId);
            rec.setTurnId(turnId);
            rec.setParentSessionId(parentSessionId);
            rec.setParentTurnId(parentTurnId);
            rec.setToolName(toolName);
            rec.setStatus("PENDING");
            // 计划卡整份计划都在 request_args 里（恢复待批卡时要按它重建正文）；2000 字上限会把计划
            // 与血缘字段一起截掉。列本身已是 TEXT，这里给计划一张更宽的额度，其余审批仍按 2000。
            int argCap = "planApproval".equals(toolName) ? 16000 : 2000;
            String stored = requestArgs == null ? "" : requestArgs;
            if (stored.length() > argCap){ stored = stored.substring(0, argCap); }
            // 先截 args 再包外壳：从中间截断 JSON 会让恢复侧的解析直接失败
            if (reason != null && !reason.isBlank()) {
                JSONObject wrapped = new JSONObject();
                wrapped.put("approvalReason", reason);
                wrapped.put("args", stored);
                stored = wrapped.toJSONString();
            }
            rec.setRequestArgs(stored);
            rec.setCreatedAt(LocalDateTime.now());
            toolApprovalMapper.insert(rec);
            notifyPendingChanged(sessionId, id, "opened");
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

    /**
     * 工具审批的 request_args 两种形状都认：{@code {approvalReason, args}} 的包装（带理由的卡）
     * 或裸 args（旧记录、提问卡与计划卡不走这里）。
     *
     * @return {@code [args, reason]}；裸 args 的 reason 为空串，解析失败原样当 args（不吞内容）
     */
    static String[] splitApprovalRequestArgs(String stored) {
        String args = stored == null ? "" : stored;
        if (!args.stripLeading().startsWith("{")){ return new String[]{args, ""}; }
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

    /** 按 ID 取那条待办记录（框架恢复路径要用：归属会话/用户/轮次都只在这张表里）。不存在返回 null。 */
    ToolApproval findApproval(String id) {
        if (id == null || id.isBlank()){ return null; }
        try {
            return toolApprovalMapper.selectById(id);
        } catch (Exception e) {
            log.debug("[AGENTX] 查待办记录失败: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 计划批准记录是它那一轮里的第几版（从 1 起）：同一轮内退回重出会落多条 planApproval，
     * 按创建时间顺序数。用于「调整自 vN」的血缘标；记录本身不属于计划卡或没有轮次时返回 1。
     */
    int planVersionOf(String planApprovalId) {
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
                            .eq(ToolApproval::getToolName, "planApproval")
                            .orderByAsc(ToolApproval::getCreatedAt)
                            .orderByAsc(ToolApproval::getId));
            for (int i = 0; i < rows.size(); i++) {
                if (planApprovalId.equals(rows.get(i).getId())){ return i + 1; }
            }
        } catch (Exception e) {
            log.debug("[PLAN] 统计计划版本失败: {}", e.getMessage());
        }
        return 1;
    }

    /** 框架待办被答复/裁决：把这一行落成终态（超时与忽略都不代答，只标状态）。 */
    void resolveFrameworkPending(String id, String status, String uid, String answer) {
        try {
            ToolApproval rec = id == null ? null : toolApprovalMapper.selectById(id);
            if (rec == null || uid != null && !uid.equals(rec.getUserId())){ return; }
            rec.setStatus(status);
            if (answer != null && !answer.isBlank()){ rec.setAnswer(answer); }
            rec.setResolvedAt(LocalDateTime.now());
            if (toolApprovalMapper.updateById(rec) > 0) {
                notifyPendingChanged(rec.getSessionId(), id, "resolved");
            }
        } catch (Exception e) {
            log.warn("[AGENTX] 框架待办终态回写失败: {}", e.getMessage());
        }
    }

    /** 这条待办是否属于框架引擎且仍在等（恢复端点据此标 live，避免「卡片取回却没人能答」）。 */
    java.util.Set<String> pendingIdsOf(String sessionId, String uid) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        if (sessionId == null){ return out; }
        try {
            for (ToolApproval rec : toolApprovalMapper.selectList(new LambdaQueryWrapper<ToolApproval>()
                    .eq(ToolApproval::getSessionId, sessionId)
                    .eq(ToolApproval::getUserId, uid)
                    .eq(ToolApproval::getStatus, "PENDING"))) {
                if (rec.getId() != null){ out.add(rec.getId()); }
            }
        } catch (Exception e) {
            log.debug("[AGENTX] 列待办失败（按空集处理）: {}", e.getMessage());
        }
        return out;
    }

    /**
     * 同一根会话下、同一把工具仍挂着的其它审批卡（用于「本次会话都允许」时一并放行）。
     * <p>只认根会话与直接子代（团队/分支的 parent_session_id 落的就是根）；更深的嵌套下一次调用
     * 已经能读到根 grants，不再靠这张表推导。
     */
    List<ToolApproval> pendingSameToolUnderRoot(String rootSessionId, String toolName,
                                                String uid, String excludeId) {
        if (rootSessionId == null || rootSessionId.isBlank()
                || toolName == null || toolName.isBlank()) { return List.of(); }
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
     * 从通知恢复审批卡：按 id 取审批记录（仅本人可查；不存在/非本人/已失效返回 null）。
     * 用于用户点开 tool.approval 通知后，在会话内重建审批卡——刷新丢失的 SSE 卡据此补回。
     */
    ToolApproval getApproval(String approvalId, String uid) {
        if (approvalId == null || approvalId.isBlank()){ return null; }
        try {
            ToolApproval rec = toolApprovalMapper.selectById(approvalId);
            if (rec == null || rec.getUserId() == null || !rec.getUserId().equals(uid)){ return null; }
            return rec;
        } catch (Exception e) {
            log.warn("[TOOL] 恢复审批查询失败 approvalId={}: {}", approvalId, e.getMessage());
            return null;
        }
    }

    /** 同 {@link #getApproval} 的对外视图（深链恢复端点用，不把实体交给 Controller）。 */
    HitlApprovalRecordVo getApprovalView(String approvalId, String uid) {
        ToolApproval rec = getApproval(approvalId, uid);
        if (rec == null){ return null; }
        return new HitlApprovalRecordVo(rec.getId(), rec.getSessionId(), rec.getUserId(), rec.getTurnId(),
                rec.getParentSessionId(), rec.getParentTurnId(), rec.getToolName(), rec.getStatus(),
                rec.getRequestArgs(), rec.getAnswer(), rec.getCreatedAt(), rec.getResolvedAt());
    }

    /**
     * 用户裁决工具审批：仅发起该轮问答的用户本人可批（uid 比对，内存态与 DB 双重校验）；
     * 内存态丢失（进程重启/已超时）时仍可更新 DB 审计记录（幂等），但无法唤醒已死的工具线程。
     */
    boolean resolveApproval(String approvalId, boolean approved, String uid) {
        if (approvalId == null || approvalId.isBlank()){ return false; }
        String status = approved ? "APPROVED" : "REJECTED";
        boolean dbOk = markApprovalResolved(approvalId, status, uid);
        HitlPendingRegistry.PendingApproval p = registry.pendingApprovals.get(approvalId);
        if (p == null) {
            // 内存态缺失：DB 更新成功说明是合法裁决（或已被裁决过），返回 dbOk；线程已不可唤醒
            return dbOk;
        }
        if (uid == null || !uid.equals(p.userId())) {
            log.warn("[TOOL] 审批人非本轮用户，拒绝: approvalId={} by={}", approvalId, uid);
            return false;
        }
        return p.future().complete(approved);
    }

    /** 更新审批记录为终态（幂等：已非 PENDING 直接返回 false；uid 不匹配拒绝）。best-effort 不抛 */
    boolean markApprovalResolved(String approvalId, String status, String uid) {
        try {
            ToolApproval rec = toolApprovalMapper.selectById(approvalId);
            if (rec == null){ return false; }
            if (uid != null && !uid.equals(rec.getUserId())) {
                log.warn("[TOOL] 审批人非本轮用户（DB），拒绝: approvalId={} by={}", approvalId, uid);
                return false;
            }
            if (!"PENDING".equals(rec.getStatus())){ return false; }// 已裁决，幂等// 已裁决，幂等
            int updated = toolApprovalMapper.update(null, new LambdaUpdateWrapper<ToolApproval>()
                    .eq(ToolApproval::getId, approvalId)
                    .set(ToolApproval::getStatus, status)
                    .set(ToolApproval::getResolvedAt, LocalDateTime.now()));
            if (updated > 0) {
                notifyPendingChanged(rec.getSessionId(), approvalId, "resolved");
                return true;
            }
            return false;
        } catch (Exception e) {
            log.warn("[TOOL] 审批裁决落库失败: {}", e.getMessage());
            return false;
        }
    }

    /**
     * 待批准的工具执行审批列表（与 {@code listPendingAsks}、{@code /plan-approval/pending} 同一套恢复口径）：
     * 按会话取本人名下仍是 PENDING 的审批记录（排除提问卡与计划卡共用的那两类 tool_name）。
     * <p>为什么必须有这条：审批卡此前只有「实时 SSE 下发」和「知道 approvalId 才能查」两条路，
     * 于是刷新或换设备接回这一轮时，<b>正卡在「等你批准执行」上的那一张完全看不见</b>——而这一轮又豁免
     * 断线宽限、会一直等下去，用户读到的就是「智能体莫名其妙不动了」。铃铛深链能救，但前提是他去点了铃铛。
     * <p>{@code live=false} 同提问卡语义：记录还在但唤醒句柄已不在（进程重启/多副本挂在别的实例），
     * 批准送不回模型，前端按已失效处理而不是给一个静默失败的按钮。
     */
    List<HitlToolApprovalVo> listPendingApprovals(String sessionId, String uid) {
        List<HitlToolApprovalVo> out = new ArrayList<>();
        if (sessionId == null || sessionId.isBlank() || uid == null || uid.isBlank()){ return out; }
        long window = timeouts.approvalTimeoutMs();
        try {
            List<ToolApproval> rows = toolApprovalMapper.selectList(
                    new LambdaQueryWrapper<ToolApproval>()
                            // 父会话也要能取回子助手分支上翻的卡：两条来源取并集，其余条件照旧
                            .and(w -> w.eq(ToolApproval::getSessionId, sessionId)
                                    .or().eq(ToolApproval::getParentSessionId, sessionId))
                            .eq(ToolApproval::getUserId, uid)
                            .eq(ToolApproval::getStatus, "PENDING")
                            .notIn(ToolApproval::getToolName, "askUser", "planApproval")
                            .orderByAsc(ToolApproval::getCreatedAt));
            for (ToolApproval rec : rows) {
                HitlToolApprovalVo row = pendingApprovalRow(rec, window);
                if (row != null){ out.add(row); }
                if (out.size() >= 5){ break; }// 一步只挂一张卡，5 条纯属防御// 一步只挂一张卡，5 条纯属防御
            }
        } catch (Exception e) {
            log.warn("[TOOL] 待批准审批查询失败 session={}: {}", sessionId, e.getMessage());
        }
        return out;
    }

    private HitlToolApprovalVo pendingApprovalRow(ToolApproval rec, long window) {
        long createdMs = createdMs(rec);
        // 审批窗口只有 120s（比提问/计划短得多）：过期就别再重建一张点了没反应的卡
        long remaining = createdMs > 0 ? Math.max(0L, createdMs + window - System.currentTimeMillis()) : window;
        if (remaining <= 0){ return null; }
        // request_args 可能是「args + 为什么问」的包装（见 recordFrameworkPending），
        // 两种形状都认：旧记录是裸 args，恢复出来的卡与实时卡同文案
        String[] parts = splitApprovalRequestArgs(rec.getRequestArgs());
        // 展示名与实时审批卡同源（注册中心）：恢复出来的卡片若只给英文名，用户在同一张卡上
        // 会先看到「运行命令」、刷新后看到「execute」
        Map<String, Object> display = new LinkedHashMap<>();
        toolRegistry.putDisplayFields(display, rec.getToolName());
        return new HitlToolApprovalVo(
                rec.getId(),
                // 归属轮次：分支卡挂回**父轮**气泡（本表 turn_id 记的是子轮）。
                // 与提问卡同一口径，恢复时挂回自己那一轮而不是最后一条助手气泡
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
                registry.pendingApprovals.containsKey(rec.getId()));
    }

    private static long createdMs(ToolApproval rec) {
        return rec.getCreatedAt() == null ? 0L
                : rec.getCreatedAt().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    /**
     * 这条会话还挂着的交互里，最长的一档还剩多少毫秒（0=没有）。
     * <p>分支轮超时判断用：有人正在等答复时不要把子轮提前杀掉，让它按自己的预算收口；
     * 三类卡窗口不同，按工具名分别取。
     */
    long pendingInteractionRemainingMs(String sessionId, String uid) {
        if (sessionId == null || sessionId.isBlank()){ return 0L; }
        long now = System.currentTimeMillis();
        long max = 0L;
        try {
            LambdaQueryWrapper<ToolApproval> q = new LambdaQueryWrapper<ToolApproval>()
                    .eq(ToolApproval::getSessionId, sessionId)
                    .eq(ToolApproval::getStatus, "PENDING");
            if (uid != null && !uid.isBlank()){ q.eq(ToolApproval::getUserId, uid); }
            for (ToolApproval rec : toolApprovalMapper.selectList(q)) {
                long window = switch (rec.getToolName() == null ? "" : rec.getToolName()) {
                    case "askUser" -> timeouts.askTimeoutMs();
                    case "planApproval" -> timeouts.planTimeoutMs();
                    default -> timeouts.approvalTimeoutMs();
                };
                long created = createdMs(rec);
                long remain = created > 0 ? Math.max(0L, created + window - now) : window;
                if (remain > max){ max = remain; }
            }
        } catch (Exception e) {
            log.warn("[TOOL] 查询会话待交互剩余预算失败 session={}: {}", sessionId, e.getMessage());
        }
        return max;
    }

    /**
     * 启动期清理遗留 PENDING（进程重启后内存态丢失，DB 中超时未裁决的记录置 TIMEOUT，避免审计永久挂起）。
     * <p><b>必须按卡种分窗口</b>：三张卡的等待预算差 5 倍（工具审批 120s，提问卡与计划卡各 10 分钟）。
     */
    void purgeStaleApprovals() {
        try {
            // 提问卡与计划卡同档（askTimeoutMs / planTimeoutMs），其余按审批窗口；+5s 是扫描落库时刻的偏差余量
            long askSec = timeouts.askTimeoutMs() / 1000 + 5;
            long planSec = timeouts.planTimeoutMs() / 1000 + 5;
            long approvalSec = timeouts.approvalTimeoutMs() / 1000 + 5;
            purgeStale("askUser", askSec);
            purgeStale("planApproval", planSec);
            // 工具审批卡：明确排除上面两类，它们各有自己的窗口
            purgeStale(null, approvalSec);
        } catch (Exception e) {
            log.warn("[TOOL] 遗留审批清理失败（可忽略，下次启动重试）: {}", e.getMessage());
        }
    }

    /**
     * 恢复列表就地收口：把「卡片还在、却已无人可接」的 PENDING 行统一落终态（DB 级，不依赖内存登记表）。
     * 只认 PENDING，已裁决/CONTINUED 的行不会被覆盖；调用方必须已确认这些卡没有可用的唤醒句柄。
     */
    int markPendingTerminal(Collection<String> ids, String status) {
        if (ids == null || ids.isEmpty()){ return 0; }
        try {
            return toolApprovalMapper.update(null, new LambdaUpdateWrapper<ToolApproval>()
                    .in(ToolApproval::getId, ids)
                    .eq(ToolApproval::getStatus, "PENDING")
                    .set(ToolApproval::getStatus, status)
                    .set(ToolApproval::getResolvedAt, LocalDateTime.now()));
        } catch (Exception e) {
            log.warn("[TOOL] 孤儿待办收口失败 ids={}: {}", ids.size(), e.getMessage());
            return 0;
        }
    }

    /**
     * 把某类卡里已过窗口的 PENDING 落成 TIMEOUT。
     *
     * @param toolName 卡种（{@code askUser} / {@code planApproval}）；null = 工具审批卡（排除前两类）
     */
    private void purgeStale(String toolName, long windowSec) {
        try {
            LambdaUpdateWrapper<ToolApproval> q = new LambdaUpdateWrapper<ToolApproval>()
                    .eq(ToolApproval::getStatus, "PENDING")
                    .lt(ToolApproval::getCreatedAt, LocalDateTime.now().minusSeconds(windowSec))
                    .set(ToolApproval::getStatus, "TIMEOUT")
                    .set(ToolApproval::getResolvedAt, LocalDateTime.now());
            if (toolName == null) {
                q.notIn(ToolApproval::getToolName, "askUser", "planApproval");
            } else {
                q.eq(ToolApproval::getToolName, toolName);
            }
            toolApprovalMapper.update(null, q);
        } catch (Exception e) {
            log.warn("[TOOL] 遗留审批清理失败（可忽略，下次启动重试） card={}: {}", toolName, e.getMessage());
        }
    }

    /** 会话终止：把该会话挂着的审批卡逐张落终态（返回写入条数） */
    int markApprovalsTerminal(String sessionId, String endReason) {
        int written = 0;
        for (var e : registry.pendingApprovals.entrySet()) {
            if (!sessionId.equals(e.getValue().sessionId())){ continue; }
            if (markApprovalResolved(e.getKey(), endReason, e.getValue().userId())){ written++; }
        }
        return written;
    }

    /** 会话终止：解开该会话挂着的审批等待（按拒绝） */
    void releaseSessionWaits(String sessionId) {
        registry.pendingApprovals.entrySet().stream()
                .filter(e -> sessionId.equals(e.getValue().sessionId()))
                .forEach(e -> e.getValue().future().complete(false));
    }

    /**
     * 待确认变更推给根会话的长期订阅（团队任务面板/待确认横幅据此刷新，不再轮询）。
     * 只对团队成员会话或已开启团队的根会话发；普通会话不发，避免无意义流量。
     */
    private void notifyPendingChanged(String sessionId, String approvalId, String action) {
        if (sessionLiveHub == null || sessionService == null || sessionId == null || sessionId.isBlank()){ return; }
        try {
            Session s = sessionService.sessionById(sessionId);
            if (s == null){ return; }
            String root = s.getRootSessionId() == null || s.getRootSessionId().isBlank()
                    ? s.getId() : s.getRootSessionId();
            boolean teamSession = SessionService.KIND_TEAM.equals(s.getKind());
            if (!teamSession && !sessionService.isTeamEnabled(root)){ return; }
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
}
