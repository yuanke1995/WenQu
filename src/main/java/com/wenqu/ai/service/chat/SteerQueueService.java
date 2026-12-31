package com.wenqu.ai.service.chat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.run.RunLiveControl;
import com.wenqu.ai.run.RunSteerControl;
import com.wenqu.ai.agent.chat.SteerQueueHooks;
import com.wenqu.ai.mapper.SteerItemMapper;
import com.wenqu.ai.model.SteerItem;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.vo.chat.SteerItemVo;
import com.wenqu.ai.vo.chat.SteerNowVo;
import lombok.extern.slf4j.Slf4j;

/**
 * 运行中插话的待发队列：服务端持有、前端读投影。
 * <p><b>为什么不留在前端</b>：队列原来只活在前端内存，刷新即丢；「等这一轮开跑再送」也就只能是
 * 一个只在本页有效的承诺。
 * <p><b>为什么不会变成第二套轮次控制</b>：这里只做一件事——把排队的话 {@code steer} 进<b>已经活着的轮</b>，
 * 永不 {@code submit}。轮什么时候开跑由既有的用户轮/目标轮决定，队列只在「这一轮真的开跑」时被唤醒
 * （{@link SteerQueueHooks#drain(String)}）。
 * <p><b>状态机</b>：PENDING（排队）→ STEERED（已进框架 inbox，等模型听到）→ APPLIED（{@code inbox/applied} 到了）；
 * DROPPED 是用户删除或会话/目标终态收敛。所有流转都是 CAS，多副本同时 drain 只有一个能抢到同一行。
 */
@Slf4j
@Service
public class SteerQueueService implements SteerQueueHooks {

    /** 与 {@code /chat/steer} 的单条上限同一个尺子 */
    private static final int MAX_CHARS = 800;
    /** 一次 drain 最多送几条：队列是用户手打的短句，不该在一拍里刷出几十条 */
    private static final int MAX_DRAIN = 20;
    /** 抢到之后进程没了：超过这么久仍停在 STEERED 的行退回排队（可能就是重复一句的窗口） */
    private static final int STALE_SECONDS = 120;

    private final SteerItemMapper mapper;
    private final SessionService sessions;
    private final RunLiveControl runtime;
    /** 附件元信息（含体积）落库口径与本轮提问同一份：队列投影据此回显，送达时按 fileId 现读正文 */
    private final ChatAttachmentService chatAttachments;

    public SteerQueueService(SteerItemMapper mapper, SessionService sessions, RunLiveControl runtime,
                             ChatAttachmentService chatAttachments) {
        this.mapper = mapper;
        this.sessions = sessions;
        this.runtime = runtime;
        this.chatAttachments = chatAttachments;
    }

    /** 入队：只落库，不发请求。图片按原始 data URL 存、附件按元信息存，排队期间刷新也能恢复并在送达时进模型。 */
    public SteerItemVo enqueue(String sessionId, String userId, String text, List<String> images,
                                       List<com.wenqu.ai.dto.ChatRequest.Attachment> attachments) {
        sessions.assertOwned(sessionId, userId);
        String clean = text == null ? "" : text.strip();
        if (clean.isEmpty()){ throw new IllegalArgumentException("缺少插话内容"); }
        if (clean.length() > MAX_CHARS){ clean = clean.substring(0, MAX_CHARS) + "…"; }
        SteerItem item = new SteerItem();
        item.setId(UUID.randomUUID().toString().replace("-", ""));
        item.setTenantId(com.wenqu.ai.util.TenantContext.current());
        item.setSessionId(sessionId);
        item.setUserId(userId);
        item.setText(clean);
        List<String> imgs = images == null ? List.of()
                : images.stream().filter(u -> u != null && u.startsWith("data:")).toList();
        item.setImages(imgs.isEmpty() ? null : JSON.toJSONString(imgs));
        List<Map<String, Object>> metas = chatAttachments.metas(attachments, userId);
        item.setAttachments(metas.isEmpty() ? null : JSON.toJSONString(metas));
        item.setStatus("PENDING");
        item.setAttempts(0);
        // 显式给时间：插入回包要直接给前端排序用，DB 默认值不会回填到实体
        item.setCreatedAt(java.time.LocalDateTime.now());
        // 唯一键 uk_steer_active_dedup 保证同会话同用户同一句话只受理一次：
        // 客户端重试/并发双写返回同一条已受理行，不会落成两条 PENDING 被 drain 送两遍。
        int inserted = mapper.insertIfAbsent(item);
        if (inserted == 0) {
            SteerItem existing = mapper.activeByText(sessionId, userId, clean);
            if (existing != null) {
                log.info("[STEER-QUEUE] 同句已受理，复用原队列项: session={} item={}", sessionId, existing.getId());
                return view(existing);
            }
        }
        log.info("[STEER-QUEUE] 入队: session={} item={} 字数={} 图={} 附件={}",
                sessionId, item.getId(), clean.length(), imgs.size(), metas.size());
        return view(item);
    }

    /** 队列投影（刷新/换设备恢复）：还在排队与已送出等听到的都回。 */
    public List<SteerItemVo> list(String sessionId, String userId) {
        sessions.assertOwned(sessionId, userId);
        List<SteerItemVo> out = new ArrayList<>();
        for (SteerItem it : mapper.pendingOf(sessionId)) {
            if (userId.equals(it.getUserId())){ out.add(view(it)); }
        }
        return out;
    }

    /** 立即发送：抢这一行再送；送不进去退回排队并把原因写在行上（界面看得见，不静默吞）。 */
    public SteerNowVo steerNow(String sessionId, String userId, String itemId) {
        sessions.assertOwned(sessionId, userId);
        SteerItem item = itemId == null ? null : mapper.byId(itemId);
        if (item == null || !sessionId.equals(item.getSessionId()) || !userId.equals(item.getUserId())) {
            return new SteerNowVo(false, "notFound", null);
        }
        if (!"PENDING".equals(item.getStatus())) {
            return new SteerNowVo(false, "notPending", item.getStatus());
        }
        boolean sent = deliver(item, userId);
        return new SteerNowVo(sent, sent ? "" : "noLiveRun", null);
    }

    /** 丢弃：只允许丢还在排队的项（已送出的等模型听到，不能假装撤回）。 */
    public boolean drop(String sessionId, String userId, String itemId) {
        sessions.assertOwned(sessionId, userId);
        return mapper.drop(itemId, userId, sessionId) > 0;
    }

    /**
     * 这一轮开跑了：把该会话排队的插话逐个送进去。
     * <p>由引擎在框架 {@code inbox/opened} 时调用——那一刻 run 才真的活着，早一步 steer 必被拒。
     */
    @Override
    public void drain(String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return; }
        String uid = runtime.activeTurnOwner(sessionId);
        if (uid == null){ return; }
        // 崩溃窗口兜底：抢到之后进程没了、又没有回执的行，重新排队（宁可重发也不能静默丢）
        mapper.reviveStale(sessionId, STALE_SECONDS);
        List<SteerItem> items = mapper.pendingOf(sessionId);
        if (items.isEmpty()){ return; }
        log.info("[STEER-QUEUE] 本轮开跑，处理排队插话: session={} owner={} pending={}",
                sessionId, uid, items.size());
        int sent = 0;
        for (SteerItem it : items) {
            if (!"PENDING".equals(it.getStatus()) || !uid.equals(it.getUserId())){ continue; }
            if (sent >= MAX_DRAIN){ break; }
            if (deliver(it, uid)){ sent++; }
        }
        if (sent > 0){ log.info("[STEER-QUEUE] 本轮开跑，已送达 {} 条排队插话: session={}", sent, sessionId); }
    }

    /** 框架确认某条插话写进了上下文：按收据把行置 APPLIED。 */
    @Override
    public void applied(String sessionId, String receiptId) {
        if (receiptId == null || receiptId.isBlank()){ return; }
        try {
            mapper.applied(receiptId);
        } catch (RuntimeException e) {
            log.warn("[STEER-QUEUE] 标记已应用失败 receipt={}: {}", receiptId, e.getMessage());
        }
    }

    /** 会话/目标终态：还排着的项不能再假装「等轮开跑」。 */
    public int dropAllPending(String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return 0; }
        return mapper.dropAllPending(sessionId);
    }

    /** 抢行 → 送达；失败退回排队（CAS，多副本只有一个能送同一行）。 */
    private boolean deliver(SteerItem item, String uid) {
        if (mapper.claim(item.getId(), null) == 0){ return false; }
        try {
            RunSteerControl.SteerOutcome o = runtime.steerTurnDetailed(
                    item.getSessionId(), uid, item.getText(), imagesOf(item), attachmentsOf(item));
            if (o == null) {
                mapper.release(item.getId(), "这一轮不收插话");
                return false;
            }
            mapper.setReceipt(item.getId(), o.receiptId(), o.turnId());
            return true;
        } catch (RuntimeException e) {
            mapper.release(item.getId(), trim(e.getMessage()));
            log.warn("[STEER-QUEUE] 送达异常 item={}: {}", item.getId(), e.getMessage());
            return false;
        }
    }

    private static List<String> imagesOf(SteerItem item) {
        String raw = item.getImages();
        if (raw == null || raw.isBlank()){ return List.of(); }
        try {
            return JSON.parseArray(raw, String.class);
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    /** 落库的附件元信息（[{name,mime,size,fileId}]）→ 送达用的引用（正文由运行时按 fileId 现读）。 */
    private static List<com.wenqu.ai.dto.ChatRequest.Attachment> attachmentsOf(SteerItem item) {
        String raw = item.getAttachments();
        if (raw == null || raw.isBlank()){ return List.of(); }
        try {
            List<com.wenqu.ai.dto.ChatRequest.Attachment> out = new ArrayList<>();
            for (Map<String, Object> m : metaListOf(raw)) {
                Object fid = m.get("fileId");
                if (fid == null || String.valueOf(fid).isBlank()){ continue; }
                com.wenqu.ai.dto.ChatRequest.Attachment a = new com.wenqu.ai.dto.ChatRequest.Attachment();
                a.setFileId(String.valueOf(fid));
                a.setName(m.get("name") == null ? "" : String.valueOf(m.get("name")));
                a.setMime(m.get("mime") == null ? "" : String.valueOf(m.get("mime")));
                out.add(a);
            }
            return out;
        } catch (RuntimeException e) {
            log.warn("[STEER-QUEUE] 附件元信息解析失败（按无附件送达）: {}", e.getMessage());
            return List.of();
        }
    }

    /** 附件元信息 JSON → 列表；坏值按空处理（队列不能因为一行的旧数据送不出去）。 */
    private static List<Map<String, Object>> metaListOf(String raw) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : JSON.parseArray(raw)) {
            if (o instanceof Map<?, ?> map) {
                Map<String, Object> m = new LinkedHashMap<>();
                map.forEach((k, v) -> m.put(String.valueOf(k), v));
                out.add(m);
            }
        }
        return out;
    }

    private static String trim(String s) {
        if (s == null){ return "送达失败"; }
        return s.length() > 190 ? s.substring(0, 190) : s;
    }

    private static SteerItemVo view(SteerItem it) {
        return new SteerItemVo(
                it.getId(),
                it.getText(),
                imagesOf(it),
                attachmentsMetaOf(it),
                it.getStatus(),
                it.getAttempts() == null ? 0 : it.getAttempts(),
                it.getLastError() == null ? "" : it.getLastError(),
                it.getCreatedAt() == null ? 0L : it.getCreatedAt().toInstant(java.time.ZoneOffset.UTC).toEpochMilli());
    }

    /** 投影里的附件元信息（原样回）：前端队列条目要按它显示「+N 个附件」并在取回后能重发。 */
    private static List<Map<String, Object>> attachmentsMetaOf(SteerItem it) {
        String raw = it.getAttachments();
        if (raw == null || raw.isBlank()){ return List.of(); }
        try {
            return metaListOf(raw);
        } catch (RuntimeException e) {
            return List.of();
        }
    }
}
