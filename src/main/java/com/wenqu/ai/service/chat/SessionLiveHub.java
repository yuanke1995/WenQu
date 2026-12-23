package com.wenqu.ai.service.chat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.alibaba.fastjson2.JSON;
import lombok.extern.slf4j.Slf4j;

/**
 * 会话级事件推送中心：一条会话一条长期订阅（SSE），推送「会话自身发生的事」——
 * 后台/团队唤醒轮起止、团队任务/消息/成员/待确认变更。
 *
 * <p>与 {@link ChatRunBus} 的分工：ChatRunBus 管「一轮问答的逐字帧」，只在本轮有观众时存在；
 * 本中心管「会话级的稀疏事件」，页面打开期间一直在线。没有活动轮时后台轮次/成员事件也能触达前端，
 * 前端据此按需接流（/chat/resume）或刷新团队面板，不再靠定时探测。
 *
 * <p>协议：首帧 {@code snapshot}（带当前 seq / 是否 resync / 当前是否有轮在跑），之后每条事件
 * {@code {type,content,sessionId,seq}}；seq 按会话单调递增，客户端丢弃重复帧。重连时带 afterSeq，
 * 若与服务端当前 seq 不一致则 snapshot 标 {@code resync=true}，客户端做一次全量对账（历史 + 团队状态）。
 *
 * <p>单副本内存态：与团队 ADR §6「单副本前提」一致；多副本横向扩容时再把广播层接到 Redis。
 *
 * @author yuanke
 */
@Slf4j
@Service
public class SessionLiveHub {

    private static final long HEARTBEAT_MS = 15_000L;

    private final Map<String, SessionChannel> channels = new ConcurrentHashMap<>();
    private ScheduledExecutorService heartbeat;

    private static final class Sub {
        final SseEmitter emitter;
        Sub(SseEmitter emitter) { this.emitter = emitter; }
    }

    private static final class SessionChannel {
        long seq;
        final List<Sub> subs = new ArrayList<>();
    }

    @PostConstruct
    void start() {
        heartbeat = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "session-live-heartbeat");
            t.setDaemon(true);
            return t;
        });
        heartbeat.scheduleWithFixedDelay(this::heartbeat, HEARTBEAT_MS, HEARTBEAT_MS, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    void stop() {
        if (heartbeat != null) { heartbeat.shutdownNow(); }
        channels.clear();
    }

    /**
     * 订阅会话事件：锁内发 snapshot 并登记订阅者，保证 snapshot 之后产生的事件不会漏。
     *
     * @param afterSeq      客户端已收到的最后 seq（首次连接为 null）
     * @param snapshotState 快照业务字段（如 running / turnId）
     */
    public void subscribe(String sessionId, Long afterSeq, Map<String, Object> snapshotState, SseEmitter emitter) {
        if (sessionId == null || sessionId.isBlank() || emitter == null) { return; }
        SessionChannel channel = channels.computeIfAbsent(sessionId, k -> new SessionChannel());
        synchronized (channel) {
            long current = channel.seq;
            boolean resync = afterSeq != null && afterSeq != current;
            Map<String, Object> snap = new LinkedHashMap<>();
            if (snapshotState != null) { snap.putAll(snapshotState); }
            snap.put("seq", current);
            snap.put("resync", resync);
            String frame = ChatRunBus.frame("snapshot", JSON.toJSONString(snap), sessionId, current, null);
            if (!send(emitter, "snapshot", frame)) {
                completeQuietly(emitter);
                if (channel.subs.isEmpty()) { channels.remove(sessionId, channel); }
                return;
            }
            Sub sub = new Sub(emitter);
            channel.subs.add(sub);
            emitter.onCompletion(() -> remove(sessionId, channel, sub));
            emitter.onTimeout(() -> remove(sessionId, channel, sub));
            emitter.onError(e -> remove(sessionId, channel, sub));
        }
    }

    /** 发一条会话事件（无订阅者时直接忽略；不保留历史，重连靠 snapshot resync 对账）。 */
    public void publish(String sessionId, String type, String content) {
        if (sessionId == null || sessionId.isBlank() || type == null || type.isBlank()) { return; }
        SessionChannel channel = channels.get(sessionId);
        if (channel == null) { return; }
        synchronized (channel) {
            if (channel.subs.isEmpty()) { return; }
            long seq = ++channel.seq;
            String frame = ChatRunBus.frame(type, content == null ? "" : content, sessionId, seq, null);
            for (Sub sub : new ArrayList<>(channel.subs)) {
                if (!send(sub.emitter, type, frame)) {
                    channel.subs.remove(sub);
                    completeQuietly(sub.emitter);
                }
            }
            if (channel.subs.isEmpty()) { channels.remove(sessionId, channel); }
        }
    }

    private void remove(String sessionId, SessionChannel channel, Sub sub) {
        synchronized (channel) {
            channel.subs.remove(sub);
            if (channel.subs.isEmpty()) { channels.remove(sessionId, channel); }
        }
    }

    /** 团队根会话唤醒轮起止：只发到根会话的长期订阅，前端据此接流或历史对账。 */
    public void publishTeamTurn(String sessionId, String type, String turnId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("turnId", turnId == null ? "" : turnId);
        m.put("source", "team");
        publish(sessionId, type, JSON.toJSONString(m));
    }

    /** 定时心跳：保活连接并清理已断开的订阅。 */
    void heartbeat() {
        for (Map.Entry<String, SessionChannel> e : channels.entrySet()) {
            SessionChannel channel = e.getValue();
            synchronized (channel) {
                if (channel.subs.isEmpty()) {
                    channels.remove(e.getKey(), channel);
                    continue;
                }
                String frame = ChatRunBus.frame("ping", "{}", e.getKey(), 0, null);
                for (Sub sub : new ArrayList<>(channel.subs)) {
                    if (!send(sub.emitter, "ping", frame)) {
                        channel.subs.remove(sub);
                        completeQuietly(sub.emitter);
                    }
                }
                if (channel.subs.isEmpty()) { channels.remove(e.getKey(), channel); }
            }
        }
    }

    private static boolean send(SseEmitter emitter, String type, String frame) {
        try {
            emitter.send(SseEmitter.event().name(type).data(frame));
            return true;
        } catch (Exception ex) {
            log.debug("[LIVE] 会话事件发送失败（摘除订阅）: {}", ex.getMessage());
            return false;
        }
    }

    private static void completeQuietly(SseEmitter emitter) {
        try { emitter.complete(); } catch (Exception ignored) { /* 已断开：忽略 */ }
    }
}
