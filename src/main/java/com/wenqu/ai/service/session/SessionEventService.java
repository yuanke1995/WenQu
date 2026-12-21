package com.wenqu.ai.service.session;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.mapper.SessionEventMapper;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.model.Message;
import com.wenqu.ai.model.SessionEvent;
import com.wenqu.ai.service.config.ConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 会话事件账本（结构性事件的旁路写入）。
 * <p>
 * 为什么要单独一张表：一轮问答的真实执行是「检索 → 工具若干步 → 人在回路裁决 → 生成 → 终态」，
 * 而这些过程只活在两条地方——SSE 流（断开即蒸发）和助手消息里的 JSON blob（只有终态快照，
 * 没有先后与耗时口径）。有了按写入顺序可枚举的事件行，停止/断线重连/过程回放才有共同的底座可挂。
 * <p>
 * 边界（刻意的）：<b>只服务回放与审计，不进模型输入</b>；正文与 token/thinking/deep_plan_delta 这类
 * 高频增量不落本表，仍由消息表承担。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SessionEventService {

    /** 载荷摘要上限（与审批入参同量级：审计够用，又不至于让账本行比消息本身还大） */
    private static final int PAYLOAD_MAX = 4000;
    /** 大载荷上限：仅「子智能体运行过程」一类的整段帧流用（列是 MEDIUMTEXT） */
    private static final int PAYLOAD_MAX_LARGE = 200_000;

    private final SessionEventMapper sessionEventMapper;
    private final MessageMapper messageMapper;
    private final ConfigService configService;

    /** 事件落库失败计数：只做告警可见性，不阻断问答（事件是回放旁路，不是回答内容） */
    private final java.util.concurrent.atomic.AtomicLong appendFailures =
            new java.util.concurrent.atomic.AtomicLong();

    public long appendFailures() {
        return appendFailures.get();
    }

    /**
     * 记一条事件。<b>写失败不影响问答，但必须可见</b>：返回 null + ERROR 日志 + 累计计数，
     * 不再只留一行 warn 让数据残缺在监控里消失。
     * <p>账本恒开：每轮过程留痕是平台默认行为，不设开关。
     */
    public Long append(String sessionId, String userId, String turnId, String type, String payload) {
        return append(new EventAppend(sessionId, userId, turnId, null, type, payload));
    }

    /**
     * 记一条事件（带目标归属：目标模式的过程面板按 {@code goal_id} 聚合账本，不新建表）。
     * <b>写失败绝不影响问答</b>：吞掉异常只留一行 warn（与产物、站内通知那类旁路同口径）。
     * @param goalId 归属目标（c_ai_goal.id）；空=非目标事件
     * @return 账本行ID（自增即游标）；未写入时 null。目标态把它记进 {@code last_event_id}，
     *         前端刷新后可以从这个游标续读，而不是整段重放。
     */
    public record EventAppend(String sessionId, String userId, String turnId, String goalId,
                              String type, String payload) {
    }

    public Long append(EventAppend e) {
        return doAppend(e, PAYLOAD_MAX);
    }

    /** 目标域事件便捷入口：从 Goal 取会话/用户/目标归属，turnId 显式传（收口时不一定落在 lastTurnId）。 */
    public Long appendForGoal(Goal goal, String turnId, String type, String payload) {
        return append(new EventAppend(goal.getSessionId(), goal.getUserId(), turnId, goal.getId(), type, payload));
    }

    /**
     * 记一条<b>大载荷</b>事件：与 {@link #append} 同一套旁路纪律，只是放得下一整段过程——
     * 目前唯一的使用方是子智能体运行过程（{@code type=subagent}，一支子轮的关键帧流整批落一行）。
     * 载荷超出上限仍然截断（列是 MEDIUMTEXT，200k 字符是刻意留的余量，不是列宽）。
     */
    public Long appendLarge(String sessionId, String userId, String turnId, String type, String payload) {
        return doAppend(new EventAppend(sessionId, userId, turnId, null, type, payload), PAYLOAD_MAX_LARGE);
    }

    private Long doAppend(EventAppend ev, int payloadMax) {
        String sessionId = ev.sessionId();
        String userId = ev.userId();
        String turnId = ev.turnId();
        String goalId = ev.goalId();
        String type = ev.type();
        String payload = ev.payload();
        if (sessionId == null || sessionId.isBlank() || type == null || type.isBlank()){ return null; }
        try {
            SessionEvent event = new SessionEvent();
            event.setSessionId(sessionId);
            event.setUserId(userId);
            event.setTurnId(turnId);
            event.setGoalId(goalId);
            event.setType(type);
            event.setPayload(payload == null || payload.length() <= payloadMax
                    ? payload : payload.substring(0, payloadMax) + "…");
            event.setCreatedAt(LocalDateTime.now());
            sessionEventMapper.insert(event);
            return event.getId();
        } catch (Exception e) {
            long failures = appendFailures.incrementAndGet();
            log.error("[ALERT][EVENT] 会话事件落库失败（累计 {} 次）type={} session={} {}",
                    failures, type, sessionId, e.getMessage(), e);
            return null;
        }
    }

    /**
     * 读一个会话最近的事件（过程回放的取数）：按写入顺序<b>倒序</b>取，调用方再自行分组/翻正。
     * <p>归属只认 {@code user_id}——账本按人隔离，别人的会话查不到（连「有没有事件」都不告诉）。
     * 界面上「这一轮怎么跑出来的」由这个读口做回放。
     */
    public java.util.List<SessionEvent> listRecent(String sessionId, String userId, int limit) {
        if (sessionId == null || sessionId.isBlank() || userId == null || userId.isBlank()) {
            return java.util.List.of();
        }
        int cap = limit <= 0 ? 200 : Math.min(limit, 500);
        try {
            return sessionEventMapper.selectList(new LambdaQueryWrapper<SessionEvent>()
                    .eq(SessionEvent::getSessionId, sessionId)
                    .eq(SessionEvent::getUserId, userId)
                    .orderByDesc(SessionEvent::getId)
                    .last("limit " + cap));
        } catch (Exception e) {
            log.warn("[EVENT] 会话事件读取失败 session={}: {}", sessionId, e.getMessage());
            return java.util.List.of();
        }
    }

    /**
     * 读<b>某一轮</b>的事件（按写入顺序<b>正序</b>，即发生顺序）：逐气泡「过程」的取数口径。
     * <p>与 {@link #listRecent} 的分工：那个是「这个会话最近跑过哪几轮」的会话级回放，
     * 这个是「这一条回答是怎么跑出来的」——消息行带着 turnId，按它精确取本行的那一轮，
     * 不用先扫 200 条再分组（用户点的是这一条，不是整个会话）。
     * <p>归属同样只认 {@code user_id}：别人的轮次查不到，也不告诉查不查得到。
     */
    public java.util.List<SessionEvent> listByTurn(String sessionId, String userId, String turnId, int limit) {
        if (sessionId == null || sessionId.isBlank() || userId == null || userId.isBlank()
                || turnId == null || turnId.isBlank()) {
            return java.util.List.of();
        }
        int cap = limit <= 0 ? 200 : Math.min(limit, 500);
        try {
            return sessionEventMapper.selectList(new LambdaQueryWrapper<SessionEvent>()
                    .eq(SessionEvent::getSessionId, sessionId)
                    .eq(SessionEvent::getUserId, userId)
                    .eq(SessionEvent::getTurnId, turnId)
                    .orderByAsc(SessionEvent::getId)
                    .last("limit " + cap));
        } catch (Exception e) {
            log.warn("[EVENT] 按轮读取会话事件失败 session={} turn={}: {}", sessionId, turnId, e.getMessage());
            return java.util.List.of();
        }
    }

    /**
     * 读某一轮<b>最后一次</b>写下的任务清单（账本里 {@code type=todo} 的终态快照）。
     * <p>会话表 {@code c_ai_session.todos} 只留最新一份，后续轮次一写就会把旧轮的进度顶掉；
     * 账本按 {@code (session_id, turn_id)} 精确留痕，历史已批准计划的 N/M 才能在该轮结束后仍然读回。
     *
     * @return 清单 JSON（{@code {turnId,items,updatedAt}}）；该轮没写过清单返回 null
     */
    public String latestTodoOfTurn(String sessionId, String userId, String turnId) {
        if (sessionId == null || sessionId.isBlank() || userId == null || userId.isBlank()
                || turnId == null || turnId.isBlank()) {
            return null;
        }
        try {
            java.util.List<SessionEvent> rows = sessionEventMapper.selectList(new LambdaQueryWrapper<SessionEvent>()
                    .eq(SessionEvent::getSessionId, sessionId)
                    .eq(SessionEvent::getUserId, userId)
                    .eq(SessionEvent::getTurnId, turnId)
                    .eq(SessionEvent::getType, "todo")
                    .orderByDesc(SessionEvent::getId)
                    .last("limit 1"));
            return rows.isEmpty() ? null : rows.get(0).getPayload();
        } catch (Exception e) {
            log.warn("[EVENT] 读取轮次任务清单失败 session={} turn={}: {}", sessionId, turnId, e.getMessage());
            return null;
        }
    }

    /** 问题行落库在那一轮第一条事件<b>之前</b>最多容许的间隔（前置阶段：改写/检索/思考都要时间） */
    private static final Duration BEFORE_FIRST_EVENT = Duration.ofMinutes(2);
    /** 回答行在最后一条事件<b>之后</b>最多容许的间隔（落库要走完引用自检与图片过滤） */
    private static final Duration AFTER_LAST_EVENT = Duration.ofMinutes(2);

    /**
     * 按目标读账本（过程面板深链：一个目标覆盖多轮，事件按 {@code goal_id} 聚合，不新建表）。
     * <p>与 {@link #listByTurn} 的分工：那个按轮取，这个按目标取——目标区间的好几轮要能连着回放。
     */
    public java.util.List<SessionEvent> listByGoal(String sessionId, String userId, String goalId, int limit) {
        return listByGoalAfter(sessionId, userId, goalId, 0, limit);
    }

    /**
     * 按目标 + 游标读取事件（断线重连/增量刷新）：只返回 {@code id > afterId} 的行，正序。
     * <p>没有游标时等价于 {@link #listByGoal}；有了游标，前端刷新不必整段重放。
     */
    public java.util.List<SessionEvent> listByGoalAfter(String sessionId, String userId, String goalId,
                                                        long afterId, int limit) {
        if (sessionId == null || sessionId.isBlank() || goalId == null || goalId.isBlank()
                || userId == null || userId.isBlank()) {
            return java.util.List.of();
        }
        int cap = limit <= 0 ? 300 : Math.min(limit, 1000);
        try {
            return sessionEventMapper.selectList(new LambdaQueryWrapper<SessionEvent>()
                    .eq(SessionEvent::getSessionId, sessionId)
                    .eq(SessionEvent::getGoalId, goalId)
                    .eq(SessionEvent::getUserId, userId)
                    .gt(afterId > 0, SessionEvent::getId, afterId)
                    .orderByAsc(SessionEvent::getId)
                    .last("limit " + cap));
        } catch (Exception e) {
            log.warn("[EVENT] 按目标读取会话事件失败 session={} goal={}: {}", sessionId, goalId, e.getMessage());
            return java.util.List.of();
        }
    }

    /**
     * 启动时按开关跑一次存量轮身份回填（默认关——见 {@code trace.turnIdBackfill} 的说明）。
     * <p>为什么是启动跑而不是随时点：这件事只针对没有轮身份的那批历史消息，是一次性的补账动作，
     * 不值得为它做一个带权限的运维端点；开关关掉后重启即不再扫。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void backfillTurnIdsIfEnabled() {
        if (!configService.getBoolean("trace.turnIdBackfill", false)){ return; }
        try {
            Map<String, Object> r = backfillTurnIds(false, 500);
            log.info("[回填] 存量消息轮身份补写完成：会话 {} 个 · 轮窗口 {} 个 · 补 {} 行 · 因二义跳过 {} 个。"
                            + "这是一次性动作，请在系统设置里把「存量消息补轮身份」关回。",
                    r.get("sessions"), r.get("windows"), r.get("filled"), r.get("skipped"));
        } catch (Exception e) {
            log.warn("[回填] 存量消息轮身份补写失败（不影响问答）: {}", e.getMessage());
        }
    }

    /**
     * 给历史消息补轮身份（{@code c_ai_message.turn_id} 为 NULL 的那些行）。
     * <p>能锚定的只有事件行的 {@code (turn_id, created_at)}——账本不存消息 id，也不存问题原文，
     * 所以判据收紧成「一个轮窗口里恰好只对上一问一答」：窗口内出现第二条问题或第二条回答就整窗跳过
     * （一问多答的重新生成、编辑重发、一轮多问都会撞出二义）。<b>挂错轮比不挂更坏</b>：
     * 那时用户点「看这一轮的过程」看到的是别的轮的账本，回放功能最难查的错就是这个——界面上什么都不缺。
     * <p>可补的量本来就小：账本与带 turn_id 的消息行交集有限，还要没被 30 天保留期清掉。
     * 这也是它默认关、而不是做成长期任务的原因。
     *
     * @param dryRun       true=只统计不写库（先看清能补多少）
     * @param sessionLimit 最多处理几个会话（0=默认 500，上限 5000）
     * @return {sessions, windows, filled, skipped, dryRun}
     */
    public Map<String, Object> backfillTurnIds(boolean dryRun, int sessionLimit) {
        int cap = sessionLimit <= 0 ? 500 : Math.min(sessionLimit, 5000);
        Map<String, Object> out = new LinkedHashMap<>();
        BackfillCounters counters = new BackfillCounters();
        try {
            for (String sessionId : distinctSessionsWithTurns(cap)) {
                counters.sessions++;
                backfillSession(sessionId, dryRun, counters);
            }
        } catch (Exception e) {
            log.warn("[回填] 存量轮身份补写中断（已补 {} 行）: {}", counters.filled, e.getMessage());
        }
        out.put("sessions", counters.sessions);
        out.put("windows", counters.windows);
        out.put("filled", counters.filled);
        out.put("skipped", counters.skipped);
        out.put("dryRun", dryRun);
        return out;
    }

    private static final class BackfillCounters {
        int sessions;
        int windows;
        int filled;
        int skipped;
    }

    private void backfillSession(String sessionId, boolean dryRun, BackfillCounters counters) {
        Map<String, LocalDateTime[]> byTurn = turnWindows(sessionId);
        if (byTurn.isEmpty()){ return; }
        List<Message> nulls = messagesWithoutTurn(sessionId);
        if (nulls.isEmpty()){ return; }
        Set<String> claimed = new LinkedHashSet<>();
        for (Map.Entry<String, LocalDateTime[]> e : byTurn.entrySet()) {
            counters.windows++;
            backfillWindow(e, nulls, claimed, dryRun, counters);
        }
    }

    private void backfillWindow(Map.Entry<String, LocalDateTime[]> e, List<Message> nulls,
                                Set<String> claimed, boolean dryRun, BackfillCounters counters) {
        LocalDateTime from = e.getValue()[0].minus(BEFORE_FIRST_EVENT);
        LocalDateTime to = e.getValue()[1].plus(AFTER_LAST_EVENT);
        List<Message> asks = new ArrayList<>();
        List<Message> answers = new ArrayList<>();
        collectWindowMessages(new WindowScan(nulls, claimed, from, to), asks, answers);
        if (asks.size() != 1 || answers.size() > 1) {
            counters.skipped++;   // 二义：这一窗对不上唯一的一问
            return;
        }
        claimed.add(asks.get(0).getId());
        if (!answers.isEmpty()){ claimed.add(answers.get(0).getId()); }
        if (dryRun) {
            counters.filled += 1 + answers.size();
            return;
        }
        for (Message m : answers) {
            if (writeTurnId(m.getId(), e.getKey())){ counters.filled++; }
        }
        if (writeTurnId(asks.get(0).getId(), e.getKey())){ counters.filled++; }
    }

    /** 时间窗扫描范围：待补消息、已认领集合与起止时间。 */
    private record WindowScan(List<Message> nulls, Set<String> claimed,
                              LocalDateTime from, LocalDateTime to) {
    }

    private static void collectWindowMessages(WindowScan scan, List<Message> asks, List<Message> answers) {
        for (Message m : scan.nulls()) {
            if (scan.claimed().contains(m.getId()) || m.getCreateTime() == null){ continue; }
            if (m.getCreateTime().isBefore(scan.from()) || m.getCreateTime().isAfter(scan.to())){ continue; }
            if ("user".equals(m.getRole())){ asks.add(m); }
            else if ("assistant".equals(m.getRole()) || "ai".equals(m.getRole())){ answers.add(m); }
        }
    }

    /** 有账本事件的会话（按会话去重，最多取 cap 个） */
    private List<String> distinctSessionsWithTurns(int cap) {
        return sessionEventMapper.selectList(new LambdaQueryWrapper<SessionEvent>()
                        .select(SessionEvent::getSessionId)
                        .isNotNull(SessionEvent::getTurnId)
                        .groupBy(SessionEvent::getSessionId)
                        .orderByAsc(SessionEvent::getSessionId)
                        .last("limit " + cap))
                .stream().map(SessionEvent::getSessionId).filter(java.util.Objects::nonNull).toList();
    }

    /** 该会话每一轮的时间窗（[首条事件, 末条事件]，按写入顺序而非时间戳定首末） */
    private Map<String, LocalDateTime[]> turnWindows(String sessionId) {
        Map<String, LocalDateTime[]> win = new LinkedHashMap<>();
        for (SessionEvent ev : sessionEventMapper.selectList(new LambdaQueryWrapper<SessionEvent>()
                .eq(SessionEvent::getSessionId, sessionId)
                .isNotNull(SessionEvent::getTurnId)
                .orderByAsc(SessionEvent::getId))) {
            if (ev.getTurnId() == null || ev.getTurnId().isBlank() || ev.getCreatedAt() == null){ continue; }
            LocalDateTime[] pair = win.get(ev.getTurnId());
            if (pair == null){ win.put(ev.getTurnId(), new LocalDateTime[]{ev.getCreatedAt(), ev.getCreatedAt()}); }
            else { pair[1] = ev.getCreatedAt(); }
        }
        return win;
    }

    /** 该会话还没有轮身份的消息行（按写入顺序） */
    private List<Message> messagesWithoutTurn(String sessionId) {
        return messageMapper.selectList(new LambdaQueryWrapper<Message>()
                .eq(Message::getSessionId, sessionId)
                .isNull(Message::getTurnId)
                .orderByAsc(Message::getSequence));
    }

    private boolean writeTurnId(String messageId, String turnId) {
        try {
            return messageMapper.update(null, new LambdaUpdateWrapper<Message>()
                    .eq(Message::getId, messageId)
                    .isNull(Message::getTurnId)          // 只补没挂过的行：挂过的轮身份是当轮写的，比推断可信
                    .set(Message::getTurnId, turnId)) > 0;
        } catch (Exception e) {
            log.warn("[回填] 单行补写失败 message={}: {}", messageId, e.getMessage());
            return false;
        }
    }

    /**
     * 删除超过保留期的事件（≤0 = 不清理）。
     * <p>账本比会话表长得快——一轮十几条，只写不删迟早吃掉存储；与「过期会话/消息清理」挂同一个周期任务。
     * 会话被硬删后其事件会留到保留期结束（不做联表级联删）：这些行按 session_id 归属，
     * 保留期一过同样消失，代价只是窗口期内多存一段已删会话的过程记录。
     */
    public int purgeExpired(int retentionDays) {
        if (retentionDays <= 0){ return 0; }
        try {
            int n = sessionEventMapper.delete(new LambdaQueryWrapper<SessionEvent>()
                    .lt(SessionEvent::getCreatedAt, LocalDateTime.now().minusDays(retentionDays)));
            if (n > 0) {
                log.info("[CLEANUP] 超期会话事件已清理 {} 条（保留 {} 天）", n, retentionDays);
            }
            return n;
        } catch (Exception e) {
            log.warn("[CLEANUP] 超期会话事件清理失败: {}", e.getMessage());
            return 0;
        }
    }
}
