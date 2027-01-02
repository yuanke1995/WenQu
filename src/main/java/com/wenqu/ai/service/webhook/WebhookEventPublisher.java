package com.wenqu.ai.service.webhook;

import java.time.LocalDateTime;
import java.util.UUID;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.WebhookDeliveryMapper;
import com.wenqu.ai.mapper.WebhookSubscriptionMapper;
import com.wenqu.ai.model.WebhookDelivery;
import com.wenqu.ai.model.WebhookSubscription;
import com.wenqu.ai.service.chat.TurnSource;
import com.wenqu.ai.service.config.ConfigCryptoService;
import com.wenqu.ai.service.agents.AgentShareService;
import com.wenqu.ai.util.RequestUser;
import lombok.extern.slf4j.Slf4j;

/**
 * 事件发布：从事件源构造统一事件、按订阅过滤并写 {@code c_ai_webhook_delivery} outbox。
 *
 * <p>写库是同步的，由调用方的业务事务（或 {@code TransactionTemplate}）包住，
 * 保证「结果落库 ⟺ outbox 落行」同生共死；HTTP 投递一律交给 {@link WebhookDeliveryWorker} 异步执行。
 * 订阅与过滤判据收在这一处，事件源不再散落来源字面量。
 *
 * @author yuanke
 */
@Slf4j
@org.springframework.stereotype.Service
public class WebhookEventPublisher {

    public static final String EVENT_TURN_FINISHED = "agent.turn.finished";
    public static final String EVENT_RUN_FINISHED = "run.finished";
    public static final String EVENT_APPROVAL_REQUIRED = "approval.required";
    public static final String EVENT_APPROVAL_RESOLVED = "approval.resolved";
    public static final String EVENT_ASKUSER_REQUIRED = "askuser.required";
    public static final String EVENT_ASKUSER_RESOLVED = "askuser.resolved";
    public static final String EVENT_TEST = "webhook.test";

    /** 所有可订阅事件（对接指引与配置页事件目录的单源） */
    public static final List<String> ALL_EVENTS = List.of(
            EVENT_TURN_FINISHED, EVENT_RUN_FINISHED,
            EVENT_APPROVAL_REQUIRED, EVENT_APPROVAL_RESOLVED,
            EVENT_ASKUSER_REQUIRED, EVENT_ASKUSER_RESOLVED);

    /** 支持的来源扩展选项（默认只发用户/API Key 顶层轮） */
    public static final Set<String> SOURCE_OPTIONS = Set.of("scheduled", "workflow", "team", "share");

    /** 按事件查订阅（批量发布与测试共用） */
    public List<WebhookSubscription> subscriptionsOf(String agentId) {
        return subscriptionMapper.selectList(new LambdaQueryWrapper<WebhookSubscription>()
                .eq(WebhookSubscription::getAgentId, agentId));
    }

    /** 64KB 正文截断；完整正文落库在 c_ai_message，宿主要长文自己按 messageId 回查 */
    public static final int CONTENT_MAX_CHARS = 64_000;

    private final WebhookSubscriptionMapper subscriptionMapper;
    private final WebhookDeliveryMapper deliveryMapper;
    private static ConfigCryptoService cryptoCodec;

    WebhookEventPublisher(WebhookSubscriptionMapper subscriptions, WebhookDeliveryMapper deliveries,
                          ConfigCryptoService cryptoService) {
        this.subscriptionMapper = subscriptions;
        this.deliveryMapper = deliveries;
        cryptoCodec = cryptoService;
    }

    /** 一个事件的全部上下文；用 record 收口，避免方法参数膨胀 */
    public record Event(String event, String uid, String agentId, String sessionId,
                        String turnId, String messageId, String runId,
                        String source, String sourceName, boolean guest, boolean apiKey,
                        Map<String, Object> data) {
        public String status() {
            Object v = data == null ? null : data.get("status");
            return v == null ? null : String.valueOf(v);
        }

        public String failure() {
            Object v = data == null ? null : data.get("failure");
            return v == null ? null : String.valueOf(v);
        }

        public Event withRunId(String runId) {
            return new Event(event, uid, agentId, sessionId, turnId, messageId, runId,
                    source, sourceName, guest, apiKey, data);
        }
    }

    private static Event withRunId(Event base, String runId) {
        return new Event(base.event(), base.uid(), base.agentId(), base.sessionId(),
                base.turnId(), base.messageId(), runId, base.source(), base.sourceName(),
                base.guest(), base.apiKey(), base.data());
    }


    /** 为所有匹配订阅写 outbox 行；返回新落行数。异常上抛，让调用方事务回滚。 */
    public int publish(Event ev) {
        if (ev == null || ev.event() == null || ev.agentId() == null || ev.agentId().isBlank()){ return 0; }
        List<WebhookSubscription> subs = subscriptionsOf(ev.agentId());
        if (subs.isEmpty()){ return 0; }
        String eventId = "evt_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        LocalDateTime now = LocalDateTime.now();
        int created = 0;
        for (WebhookSubscription sub : subs) {
            if (!matches(sub, ev)){ continue; }
            if (insertOutbox(sub, ev, eventId, now)){ created++; }
        }
        return created;
    }

    /** 单个订阅是否应收到该事件：启用、未暂停、事件勾选、来源范围通过 */
    boolean matches(WebhookSubscription sub, Event ev) {
        if (!Integer.valueOf(1).equals(sub.getEnabled())
                || !WebhookSubscription.STATUS_ACTIVE.equals(sub.getStatus())){ return false; }
        Set<String> events = readSet(sub.getEvents());
        if (!events.contains(ev.event())){ return false; }
        return sourceAllowed(sub, ev);
    }

    private boolean sourceAllowed(WebhookSubscription sub, Event ev) {
        // 无论是否扩展来源，归属与非空轮都要过基础身份闸；游客由 share 选项控制
        if (ev.guest()) {
            return readSet(sub.getFilters()).contains("share");
        }
        if (ev.uid() == null || ev.uid().isBlank() || RequestUser.SYSTEM.equals(ev.uid())
                || "guest".equals(ev.uid()) || ev.uid().startsWith(AgentShareService.VISITOR_UID_PREFIX)){
            return false;
        }
        Set<String> selected = readSources(sub.getFilters());
        if (selected.isEmpty()){ return defaultSourceAllowed(ev); }
        String src = ev.source();
        if (src == null || src.isBlank() || TurnSource.USER.equals(src)){ return true; }
        if (TurnSource.OPENRUN.equals(src) || "open-run".equals(ev.sourceName())){
            return EVENT_RUN_FINISHED.equals(ev.event()) || selected.contains(src);
        }
        return selected.contains(src);
    }

    /** 默认口径与现网逐条一致：只发用户/API Key 顶层轮；游客/定时/工作流/团队/评测/子轮不发 */
    public static boolean defaultSourceAllowed(Event ev) {
        if (ev.agentId() == null || ev.agentId().isBlank()
                || ev.uid() == null || ev.uid().isBlank()
                || RequestUser.SYSTEM.equals(ev.uid()) || "guest".equals(ev.uid())
                || ev.uid().startsWith(AgentShareService.VISITOR_UID_PREFIX)){ return false; }
        if (ev.guest()){ return false; }
        if (ev.source() != null && !ev.source().isBlank() && !TurnSource.USER.equals(ev.source())){ return false; }
        return true;
    }

    private boolean insertOutbox(WebhookSubscription sub, Event ev, String eventId, LocalDateTime now) {
        String payload = JSON.toJSONString(buildPayload(sub, ev, eventId));
        WebhookDelivery row = new WebhookDelivery();
        row.setId("whd_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20));
        row.setUid(sub.getUid() == null ? ev.uid() : sub.getUid());
        row.setAgentId(sub.getAgentId());
        row.setSubscriptionId(sub.getId());
        row.setTurnId(ev.turnId());
        row.setRunId(ev.runId());
        row.setSessionId(ev.sessionId());
        row.setEvent(ev.event());
        row.setEventId(eventId);
        row.setUrl(sub.getUrl().trim());
        row.setPayload(payload);
        row.setStatus(WebhookDelivery.STATUS_PENDING);
        row.setAttempts(0);
        row.setCreateTime(now);
        try {
            deliveryMapper.insert(row);
            return true;
        } catch (org.springframework.dao.DuplicateKeyException dup) {
            log.debug("[WEBHOOK] 幂等命中，跳过重复 outbox: sub={} event={} turn={} run={}",
                    sub.getId(), ev.event(), ev.turnId(), ev.runId());
            return false;
        }
    }

    /** v1=旧扁平结构（与现网逐字一致）；v2=统一 envelope，业务字段进 data */
    Map<String, Object> buildPayload(WebhookSubscription sub, Event ev, String eventId) {
        Map<String, Object> data = new LinkedHashMap<>(ev.data() == null ? Map.of() : ev.data());
        if (ev.status() != null && !data.containsKey("status")){ data.put("status", ev.status()); }
        if (ev.failure() != null && !ev.failure().isBlank()){ data.put("failure", clip(ev.failure(), 500)); }
        return buildV2Payload(sub, ev, eventId, data);
    }

    private Map<String, Object> buildV2Payload(WebhookSubscription sub, Event ev,
                                               String eventId, Map<String, Object> data) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("id", eventId);
        p.put("event", ev.event());
        p.put("version", "2");
        p.put("createdAt", LocalDateTime.now().toString());
        p.put("subscriptionId", sub.getId());
        p.put("deliveryId", "");
        p.put("attempt", 1);
        data.put("event", ev.event());
        p.put("data", data);
        return p;
    }

    /** 解析来源范围 JSON（{"sources":[...]}），空或非法=空集 */
    public static Set<String> readSources(String json) {
        if (json == null || json.isBlank()){ return Set.of(); }
        try {
            Map<?, ?> m = JSON.parseObject(json, Map.class);
            Object src = m == null ? null : m.get("sources");
            if (src instanceof List<?> list) {
                Set<String> out = new LinkedHashSet<>();
                for (Object item : list) {
                    if (item != null){ out.add(String.valueOf(item)); }
                }
                return out;
            }
            return Set.of();
        } catch (Exception e) {
            return Set.of();
        }
    }

    /** 解析 JSON 字符串数组（事件/来源），空或非法=空集 */
    public static Set<String> readSet(String json) {
        if (json == null || json.isBlank()){ return Set.of(); }
        try {
            List<String> list = JSON.parseArray(json, String.class);
            if (list == null){ return Set.of(); }
            Set<String> out = new LinkedHashSet<>();
            for (String s : list) {
                if (s != null && !s.isBlank()){ out.add(s.trim()); }
            }
            return out;
        } catch (Exception e) {
            return Set.of();
        }
    }

    public static String writeSet(Set<String> values) {
        return JSON.toJSONString(values == null ? List.of() : values);
    }

    /** 解密订阅密钥（解不开按无签名出站，与 HTTP 工具鉴权同一兜底口径） */
    public String decryptSecret(String stored) {
        return decrypt(stored);
    }


    /** 加密 JWE 密文（订阅密钥与自定义头只写不读） */
    public static String encrypt(String plain) {
        try {
            return cryptoCodec.encrypt(plain);
        } catch (Exception e) {
            throw new com.wenqu.ai.common.BizException("回调密钥加密失败");
        }
    }

    /** 解密 JWE 密文（静态工具，worker 与测试发送共用） */
    public static String decrypt(String stored) {
        if (stored == null || stored.isBlank()){ return null; }
        try {
            String plain = cryptoCodec.decrypt(stored);
            return plain == null || plain.isBlank() ? null : plain;
        } catch (Exception e) {
            log.warn("[WEBHOOK] 回调密钥解密失败，按无签名出站: {}", e.getMessage());
            return null;
        }
    }

    private static String clip(String s, int max) {
        if (s == null){ return null; }
        return s.length() <= max ? s : s.substring(0, max) + "\n…（超长截断，完整正文请按 messageId 回查）";
    }
}
