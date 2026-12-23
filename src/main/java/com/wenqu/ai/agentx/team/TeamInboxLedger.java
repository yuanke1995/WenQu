package com.wenqu.ai.agentx.team;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.mapper.TeamInboxItemMapper;
import com.wenqu.ai.model.TeamInboxItem;
import com.wenqu.ai.service.chat.SessionLiveHub;
import com.wenqu.ai.vo.team.TeamInboxItemVo;
import com.wenqu.ai.vo.team.TeamInboxVo;
import io.agentscope.harness.agent.bus.BusEntry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 团队消息收件箱的唯一投递与账本实现（对标 DSH/ZCode 的 inbox queue）。
 *
 * <p>同一份账本承担三件事：
 * <ul>
 *   <li><b>持久记录</b>：每次投递先落 {@code c_ai_team_inbox_item}（{@code QUEUED}），再写框架
 *       {@code agentscope:inbox:{sessionId}}（与 {@code InboxMiddleware} 同格式），写失败可重试；</li>
 *   <li><b>消费判定</b>：{@link #onDrain} 在框架 {@code InboxMiddleware} 取空收件箱时把对应项置
 *       {@code APPLIED}，并过滤掉用户已取消/失败的项（即使取消时 Redis 删除漏了也不会进模型）；</li>
 *   <li><b>队列投影</b>：{@link #queue} 把排队中与最近已读投影给 UI；状态变化经
 *       {@link SessionLiveHub} 推 {@code team_inbox} 帧，前端复用 {@code EVENTS.TEAM} 刷新。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TeamInboxLedger {

    /** 入队写 Redis 的尝试目标；{@code dedupKey} 为 null 时不去重。 */
    public record Delivery(String rootSessionId, String targetSessionId, String memberName,
                           String kind, String sender, String text, String dedupKey) {
    }

    private static final int STALE_SECONDS = 8;
    private static final int PREVIEW_CHARS = 240;

    private final TeamInboxItemMapper mapper;
    private final WenquRedisMessageBus bus;
    private final ChatRunRuntime runtime;
    private final SessionLiveHub liveHub;

    /** 唯一投递入口：幂等落库 → 写 Redis inbox → 推实时投影。返回账本行（调用方随后唤醒调度）。 */
    public TeamInboxItem deliver(Delivery d) {
        if (d == null || d.rootSessionId() == null || d.rootSessionId().isBlank()
                || d.targetSessionId() == null || d.targetSessionId().isBlank()) {
            throw new IllegalArgumentException("收件箱投递缺少根会话或目标会话");
        }
        String text = d.text() == null ? "" : d.text();
        if (d.dedupKey() != null && !d.dedupKey().isBlank()) {
            TeamInboxItem exists = mapper.byDedupKey(d.dedupKey());
            if (exists != null) { return exists; }
        }
        TeamInboxItem item = newItem(d, text);
        try {
            mapper.insert(item);
        } catch (DuplicateKeyException race) {
            TeamInboxItem exists = d.dedupKey() == null ? null : mapper.byDedupKey(d.dedupKey());
            if (exists != null) { return exists; }
            throw race;
        }
        publishRow(item);
        publishEvent(item, "delivered");
        return item;
    }

    private TeamInboxItem newItem(Delivery d, String text) {
        TeamInboxItem item = new TeamInboxItem();
        item.setId(UUID.randomUUID().toString().replace("-", ""));
        item.setRootSessionId(d.rootSessionId());
        item.setTargetSessionId(d.targetSessionId());
        item.setMemberName(d.memberName());
        item.setKind(d.kind() == null || d.kind().isBlank() ? "MESSAGE" : d.kind());
        item.setSender(d.sender());
        item.setDedupKey(d.dedupKey() == null || d.dedupKey().isBlank() ? null : d.dedupKey());
        item.setText(text);
        item.setStatus("QUEUED");
        item.setInboxPushed(0);
        item.setAttempts(0);
        item.setCreatedAt(LocalDateTime.now());
        return item;
    }

    /** 把一条 QUEUED 项写进框架 inbox（CAS 抢占，多副本不重复写）。 */
    boolean publishRow(TeamInboxItem item) {
        if (item == null || item.getId() == null){ return false; }
        if (mapper.claimPush(item.getId()) == 0) {
            // 可能已写过；若这行已经不在 QUEUED（被取消/消费）同样不写
            TeamInboxItem cur = mapper.byId(item.getId());
            return cur != null && "QUEUED".equals(cur.getStatus()) && Integer.valueOf(1).equals(cur.getInboxPushed());
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", item.getId());
        payload.put("hint", renderHint(item));
        payload.put("source", "team_event");
        try {
            bus.inboxPush(item.getTargetSessionId(), payload).block();
            item.setInboxPushed(1);
            return true;
        } catch (Exception e) {
            String err = trim(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            mapper.releasePush(item.getId(), err);
            log.warn("[TEAM-INBOX] 写 inbox 失败 id={} target={}: {}", item.getId(),
                    item.getTargetSessionId(), err);
            return false;
        }
    }

    private static String renderHint(TeamInboxItem item) {
        String member = item.getMemberName() == null || item.getMemberName().isBlank()
                ? "member" : item.getMemberName();
        return "<system-notification>Team event for " + member + " in team "
                + item.getRootSessionId() + ":\n\n" + item.getText() + "</system-notification>";
    }

    /**
     * 对账：重试未写入的 QUEUED 项；把「已写 Redis 但停留超时、且不在 inbox 队列里」的项收敛为
     * APPLIED（覆盖 Redis 弹出后进程崩溃、账本没来得及记的窗口）。
     */
    public void repair(String targetSessionId) {
        if (targetSessionId == null || targetSessionId.isBlank()){ return; }
        try {
            for (TeamInboxItem item : mapper.unpushed(targetSessionId)) {
                if ("QUEUED".equals(item.getStatus())) { publishRow(item); }
            }
            List<TeamInboxItem> stale = mapper.pushedStale(targetSessionId, STALE_SECONDS);
            if (stale.isEmpty()){ return; }
            Set<String> inQueue = new HashSet<>(bus.inboxPayloadIds(targetSessionId));
            List<String> gone = new ArrayList<>();
            for (TeamInboxItem item : stale) {
                if (!inQueue.contains(item.getId())) { gone.add(item.getId()); }
            }
            if (gone.isEmpty()){ return; }
            int n = mapper.markApplied(gone, null, LocalDateTime.now());
            log.info("[TEAM-INBOX] 对账收敛 {} 项为已读 target={} (候选 {})", n, targetSessionId, gone.size());
            for (TeamInboxItem item : stale) {
                if (gone.contains(item.getId())) { publishEvent(item, "applied"); }
            }
        } catch (Exception e) {
            log.warn("[TEAM-INBOX] 账本对账失败 target={}: {}", targetSessionId, e.toString());
        }
    }

    /** 调度真相：先对账，再看 Redis inbox 是否仍有待消费项。 */
    public boolean hasPending(String targetSessionId) {
        repair(targetSessionId);
        return bus.inboxHasPending(targetSessionId);
    }

    public int countQueued(String targetSessionId) {
        return mapper.countQueued(targetSessionId);
    }

    public int countApplied(String targetSessionId) {
        return mapper.countApplied(targetSessionId);
    }

    /** 唤醒连续无进展时把原因写回排队项（界面可见，不静默吞）。 */
    public void noteWakeError(String targetSessionId, String error) {
        try {
            mapper.noteQueuedError(targetSessionId, trim(error));
        } catch (Exception e) {
            log.debug("[TEAM-INBOX] 记录唤醒错误失败 target={}: {}", targetSessionId, e.toString());
        }
    }

    /**
     * 框架 InboxMiddleware 取空收件箱时的拦截：过滤已取消/失败项，把真正进入模型的项置 APPLIED。
     * 异常/坏数据一律按原样放行，不能让账本故障挡住模型读收件箱。
     */
    public List<BusEntry> onDrain(String sessionId, List<BusEntry> drained) {
        if (drained == null || drained.isEmpty()){ return drained == null ? List.of() : drained; }
        List<String> ids = payloadIds(drained);
        if (ids.isEmpty()){ return drained; }
        List<TeamInboxItem> rows = mapper.byIds(ids);
        if (rows.isEmpty()){ return drained; }
        Set<String> blocked = new HashSet<>();
        Set<String> applied = applyQueued(sessionId, rows, blocked);
        return filterDrained(drained, blocked, applied);
    }

    private static List<String> payloadIds(List<BusEntry> drained) {
        List<String> ids = new ArrayList<>();
        for (BusEntry entry : drained) {
            Object id = entry.payload() == null ? null : entry.payload().get("id");
            if (id != null && !String.valueOf(id).isBlank()){ ids.add(String.valueOf(id)); }
        }
        return ids;
    }

    /** QUEUED 项置 APPLIED 并二次确认未在 CAS 期间被取消；返回确已置 APPLIED 的 id。 */
    private Set<String> applyQueued(String sessionId, List<TeamInboxItem> rows, Set<String> blocked) {
        List<String> queuedIds = new ArrayList<>();
        for (TeamInboxItem row : rows) {
            if ("DROPPED".equals(row.getStatus()) || "FAILED".equals(row.getStatus())) {
                blocked.add(row.getId());
            } else if ("QUEUED".equals(row.getStatus())) {
                queuedIds.add(row.getId());
            }
        }
        Set<String> nowApplied = new HashSet<>();
        if (queuedIds.isEmpty()){ return nowApplied; }
        String turnId = null;
        try { turnId = runtime.turnIdOf(sessionId); } catch (Exception ignored) { /* 无活轮可为空 */ }
        try {
            mapper.markApplied(queuedIds, turnId, LocalDateTime.now());
            for (TeamInboxItem row : mapper.byIds(queuedIds)) {
                if ("APPLIED".equals(row.getStatus())) {
                    nowApplied.add(row.getId());
                    publishApplied(row, turnId);
                }
            }
            for (String id : queuedIds) {
                if (!nowApplied.contains(id)){ blocked.add(id); }
            }
        } catch (Exception e) {
            log.warn("[TEAM-INBOX] 标记已读失败 session={} ids={}: {}", sessionId, queuedIds.size(), e.toString());
            // 记账失败按已消费放行（消费事实是 Redis 弹出，账本靠 repair 收敛）
            nowApplied.addAll(queuedIds);
        }
        return nowApplied;
    }

    private void publishApplied(TeamInboxItem row, String turnId) {
        row.setStatus("APPLIED");
        row.setTurnId(turnId);
        publishEvent(row, "applied");
    }

    private static List<BusEntry> filterDrained(List<BusEntry> drained, Set<String> blocked,
                                                Set<String> applied) {
        if (blocked.isEmpty()){ return drained; }
        List<BusEntry> kept = new ArrayList<>();
        for (BusEntry entry : drained) {
            Object id = entry.payload() == null ? null : entry.payload().get("id");
            if (id == null || !blocked.contains(String.valueOf(id)) || applied.contains(String.valueOf(id))) {
                kept.add(entry);
            }
        }
        return kept;
    }

    /** 用户取消一条排队项：CAS 置 DROPPED + 从 Redis inbox 移除；drain 拦截也会兜住漏删。 */
    public boolean drop(String rootSessionId, String itemId) {
        if (rootSessionId == null || itemId == null){ return false; }
        TeamInboxItem item = mapper.byId(itemId);
        if (item == null || !rootSessionId.equals(item.getRootSessionId())){ return false; }
        if (mapper.markDropped(itemId, rootSessionId, "用户取消，未送达") == 0){ return false; }
        item.setStatus("DROPPED");
        item.setLastError("用户取消，未送达");
        try {
            bus.removeFromInbox(item.getTargetSessionId(), itemId);
        } catch (Exception e) {
            log.warn("[TEAM-INBOX] 取消时移除 inbox 失败 id={}: {}", itemId, e.toString());
        }
        publishEvent(item, "dropped");
        return true;
    }

    /** 队列投影：默认 QUEUED 全量 + 最近 APPLIED（可按成员过滤）。 */
    public TeamInboxVo queue(String rootSessionId, String memberSessionId, boolean includeApplied, int limit) {
        List<TeamInboxItem> queued = memberSessionId == null || memberSessionId.isBlank()
                ? mapper.listQueuedByRoot(rootSessionId)
                : mapper.listQueuedByTarget(rootSessionId, memberSessionId);
        List<TeamInboxItem> out = new ArrayList<>(queued);
        if (includeApplied) {
            int cap = Math.min(Math.max(1, limit), 100);
            List<TeamInboxItem> applied = memberSessionId == null || memberSessionId.isBlank()
                    ? mapper.listAppliedByRoot(rootSessionId, cap)
                    : mapper.listAppliedByTarget(rootSessionId, memberSessionId, cap);
            out.addAll(applied);
        }
        List<TeamInboxItemVo> vos = new ArrayList<>();
        for (TeamInboxItem item : out) { vos.add(view(item)); }
        return new TeamInboxVo(rootSessionId, queued.size(), vos);
    }

    private static TeamInboxItemVo view(TeamInboxItem item) {
        String text = item.getText() == null ? "" : item.getText();
        String preview = text.length() > PREVIEW_CHARS ? text.substring(0, PREVIEW_CHARS) + "…" : text;
        return new TeamInboxItemVo(
                item.getId(),
                item.getTargetSessionId(),
                item.getMemberName() == null ? "" : item.getMemberName(),
                item.getKind() == null ? "MESSAGE" : item.getKind(),
                item.getSender() == null ? "" : item.getSender(),
                preview,
                item.getStatus() == null ? "QUEUED" : item.getStatus(),
                epochMs(item.getCreatedAt()),
                epochMs(item.getAppliedAt()),
                item.getTurnId() == null ? "" : item.getTurnId(),
                item.getAttempts() == null ? 0 : item.getAttempts(),
                item.getLastError() == null ? "" : item.getLastError());
    }

    private static long epochMs(LocalDateTime at) {
        return at == null ? 0L : at.toInstant(ZoneOffset.UTC).toEpochMilli();
    }

    /** 队列变化推给会话级订阅：根会话（主面板）+ 目标会话（成员页）都能即时刷新。 */
    private void publishEvent(TeamInboxItem item, String change) {
        if (liveHub == null || item == null || item.getRootSessionId() == null){ return; }
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("change", change);
        f.put("id", item.getId());
        f.put("rootId", item.getRootSessionId());
        f.put("memberSessionId", item.getTargetSessionId());
        f.put("memberName", item.getMemberName());
        f.put("kind", item.getKind());
        f.put("status", item.getStatus());
        String json = JSON.toJSONString(f);
        try {
            liveHub.publish(item.getRootSessionId(), "team_inbox", json);
            if (!item.getRootSessionId().equals(item.getTargetSessionId())) {
                liveHub.publish(item.getTargetSessionId(), "team_inbox", json);
            }
        } catch (Exception e) {
            log.debug("[TEAM-INBOX] 推队列投影失败 id={}: {}", item.getId(), e.toString());
        }
    }

    private static String trim(String s) {
        if (s == null){ return "未知错误"; }
        return s.length() > 190 ? s.substring(0, 190) : s;
    }

    /** 批量查询（测试/内部用）。 */
    List<TeamInboxItem> byIds(Collection<String> ids) {
        return ids == null || ids.isEmpty() ? List.of() : mapper.byIds(new ArrayList<>(new LinkedHashSet<>(ids)));
    }
}
