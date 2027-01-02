package com.wenqu.ai.service.webhook;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.mapper.WebhookDeliveryMapper;
import com.wenqu.ai.mapper.WebhookSubscriptionMapper;
import com.wenqu.ai.model.Notification;
import com.wenqu.ai.model.WebhookDelivery;
import com.wenqu.ai.model.WebhookSubscription;
import com.wenqu.ai.service.org.NotificationService;
import com.wenqu.ai.util.OutboundWebhook;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 外部回调投递 worker：多副本抢占/租约回收、指数退避、4xx 终态、连续失败自动暂停、过期清理。
 *
 * <p>投递与重试全在异步调度线程内，任何异常只记 WARN 不上抛，绝不反过来影响问答收口。
 * 同一订阅最多 2 个在途投递；payload 一律取 outbox 行里的原始字符串，重试原样重发。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WebhookDeliveryWorker {

    /** 每次扫描最多抢占行数 */
    static final int BATCH_LIMIT = 50;
    /** 租约时长（秒）：覆盖 10s HTTP 超时与 DB 更新 */
    static final int LEASE_SEC = 60;
    /** 同一订阅允许的最大并发在途投递 */
    static final int MAX_INFLIGHT_PER_SUB = 2;
    /** 连续失败达到该次数自动暂停订阅 */
    static final int PAUSE_AFTER_FAILURES = 10;
    /** 清理保留期 */
    static final int KEEP_SUCCESS_DAYS = 30;
    static final int KEEP_FAILURE_DAYS = 90;

    /** 退避表（含首发共 6 次尝试）；失败第 n 次对应下标 n-1 */
    static final long[] BACKOFF_MINUTES = {1L, 5L, 30L, 120L, 360L};
    private static final long MAX_RETRY_AFTER_SEC = 24L * 3600L;

    private final WebhookDeliveryMapper deliveryMapper;
    private final WebhookSubscriptionMapper subscriptionMapper;
    private final NotificationService notifications;

    /** 扫描一拍：回收超期租约 + 抢占到期 pending + 逐条投递；返回处理量（空跑免记日志） */
    public int sweep() {
        LocalDateTime now = LocalDateTime.now();
        deliveryMapper.reclaimExpired(now);
        String workerId = "whw_" + UUID.randomUUID().toString().substring(0, 8);
        int claimed = deliveryMapper.claimDue(workerId, now.plusSeconds(LEASE_SEC), now, BATCH_LIMIT);
        if (claimed <= 0){ return 0; }
        List<WebhookDelivery> rows = deliveryMapper.claimedBy(workerId);
        Map<String, Integer> inflight = new LinkedHashMap<>();
        int processed = 0;
        for (WebhookDelivery row : rows) {
            String subId = row.getSubscriptionId();
            int inFlight = inflight.getOrDefault(subId, 0);
            if (inFlight >= MAX_INFLIGHT_PER_SUB) {
                releaseThrottled(row);
                continue;
            }
            inflight.put(subId, inFlight + 1);
            try {
                attempt(row);
                processed++;
            } catch (Exception e) {
                log.warn("[WEBHOOK] 单笔投递异常（不影响其余）: id={} : {}", row.getId(), e.getMessage());
            }
        }
        return processed;
    }

    /** 单次尝试并按结果收口 */
    void attempt(WebhookDelivery row) {
        WebhookSubscription sub = row.getSubscriptionId() == null ? null
                : subscriptionMapper.selectById(row.getSubscriptionId());
        if (sub == null || !Integer.valueOf(1).equals(sub.getEnabled())
                || sub.getUrl() == null || sub.getUrl().isBlank()) {
            finishTerminal(row, WebhookDelivery.STATUS_FAILED, "订阅已删除或回调已清空", null, null);
            return;
        }
        String secret = decrypt(sub.getSecret());
        String prevSecret = activePrevSecret(sub);
        String sig = WebhookSignatureService.sign(secret, row.getPayload(), prevSecret);
        Map<String, String> headers = buildHeaders(row, sub);
        headers.putAll(decodeCustomHeaders(sub.getCustomHeaders()));
        OutboundWebhook.Receipt r = OutboundWebhook.post(new OutboundWebhook.PostCall(
                new OutboundWebhook.PostRequest(row.getUrl(), row.getEvent(), headers, secret, row.getPayload()),
                new OutboundWebhook.PostOptions(sig, true)));
        settle(row, sub, r);
    }

    /** 按响应分类：2xx 成功；不可重试 4xx 立即终态；其余按退避 + 抖动排下一次 */
    void settle(WebhookDelivery row, WebhookSubscription sub, OutboundWebhook.Receipt r) {
        int attempts = nz(row.getAttempts()) + 1;
        String error = r.error() == null ? (r.ok() ? null : "HTTP " + r.status()) : clip(r.error(), 480);
        LambdaUpdateWrapper<WebhookDelivery> uw = new LambdaUpdateWrapper<WebhookDelivery>()
                .eq(WebhookDelivery::getId, row.getId())
                .set(WebhookDelivery::getAttempts, attempts)
                .set(WebhookDelivery::getLastAttemptAt, LocalDateTime.now())
                .set(WebhookDelivery::getLastStatus, r.status())
                .set(WebhookDelivery::getLastError, error)
                .set(WebhookDelivery::getResponseBody, r.body())
                .set(WebhookDelivery::getDurationMs, (int) r.durationMs())
                .set(WebhookDelivery::getClaimedBy, null)
                .set(WebhookDelivery::getLeaseUntil, null);
        if (r.ok()) {
            uw.set(WebhookDelivery::getStatus, WebhookDelivery.STATUS_SUCCESS)
                    .set(WebhookDelivery::getFinishTime, LocalDateTime.now());
            deliveryMapper.update(null, uw);
            onSuccess(sub);
            return;
        }
        boolean nonRetryable = r.status() != null && r.status() >= 400 && r.status() < 500
                && r.status() != 408 && r.status() != 409 && r.status() != 425 && r.status() != 429;
        boolean exhausted = attempts > BACKOFF_MINUTES.length;
        if (nonRetryable || exhausted) {
            String status = exhausted ? WebhookDelivery.STATUS_EXHAUSTED : WebhookDelivery.STATUS_FAILED;
            uw.set(WebhookDelivery::getStatus, status)
                    .set(WebhookDelivery::getFinishTime, LocalDateTime.now());
            deliveryMapper.update(null, uw);
            onFailure(sub, row, attempts, error);
        } else {
            LocalDateTime next = nextRetryAt(attempts, r);
            uw.set(WebhookDelivery::getStatus, WebhookDelivery.STATUS_PENDING)
                    .set(WebhookDelivery::getNextRetryAt, next);
            deliveryMapper.update(null, uw);
            bumpFailure(sub);
            log.warn("[WEBHOOK] 投递失败，{} 后重试（第 {}/{} 次）: sub={} event={} : {}",
                    next, attempts, BACKOFF_MINUTES.length + 1, row.getSubscriptionId(), row.getEvent(), error);
        }
    }

    /** 退避时间：429 优先 Retry-After（上限 24h），否则退避表 + ±10% 抖动 */
    LocalDateTime nextRetryAt(int attempts, OutboundWebhook.Receipt r) {
        long seconds = BACKOFF_MINUTES[attempts - 1] * 60L;
        if (r.status() != null && r.status() == 429){
            // Retry-After 由 OutboundWebhook 响应头解析扩展点提供时为秒数；这里退避表兜底
            seconds = Math.min(seconds, MAX_RETRY_AFTER_SEC);
        }
        long jitter = Math.round((Math.floorMod(System.nanoTime(), 2001) - 1000) / 1000.0 * seconds * 0.1);
        return LocalDateTime.now().plusSeconds(Math.max(10L, seconds + jitter));
    }

    private void onSuccess(WebhookSubscription sub) {
        subscriptionMapper.update(null, new LambdaUpdateWrapper<WebhookSubscription>()
                .eq(WebhookSubscription::getId, sub.getId())
                .set(WebhookSubscription::getConsecutiveFailures, 0)
                .set(WebhookSubscription::getLastSuccessAt, LocalDateTime.now())
                .set(WebhookSubscription::getStatus, WebhookSubscription.STATUS_ACTIVE));
    }

    private void bumpFailure(WebhookSubscription sub) {
        int failures = nz(sub.getConsecutiveFailures()) + 1;
        subscriptionMapper.update(null, new LambdaUpdateWrapper<WebhookSubscription>()
                .eq(WebhookSubscription::getId, sub.getId())
                .set(WebhookSubscription::getConsecutiveFailures, failures)
                .set(WebhookSubscription::getLastFailureAt, LocalDateTime.now()));
    }

    private void onFailure(WebhookSubscription sub, WebhookDelivery row, int attempts, String error) {
        int failures = nz(sub.getConsecutiveFailures()) + 1;
        boolean pause = failures >= PAUSE_AFTER_FAILURES;
        subscriptionMapper.update(null, new LambdaUpdateWrapper<WebhookSubscription>()
                .eq(WebhookSubscription::getId, sub.getId())
                .set(WebhookSubscription::getConsecutiveFailures, failures)
                .set(WebhookSubscription::getLastFailureAt, LocalDateTime.now())
                .set(WebhookSubscription::getStatus,
                        pause ? WebhookSubscription.STATUS_PAUSED : WebhookSubscription.STATUS_ACTIVE)
                .set(WebhookSubscription::getPausedReason,
                        pause ? "连续 " + failures + " 次投递失败，已自动暂停" : null));
        if (pause) {
            notifyOwner(row, "外部回调已自动暂停",
                    "回调 " + clip(row.getUrl(), 80) + " 连续 " + failures + " 次投递失败"
                            + "（" + error + "），已自动暂停；修复接收方后到外部回调页点「恢复」。");
        } else if (attempts > BACKOFF_MINUTES.length) {
            notifyOwner(row, "外部回调一直送不出去",
                    "回调 " + clip(row.getUrl(), 80) + " 重试 " + attempts + " 次仍失败（"
                            + error + "）；本轮结果未送达，请检查接收方服务");
        }
    }

    private void notifyOwner(WebhookDelivery row, String title, String body) {
        try {
            notifications.create(new NotificationService.NotifyCmd(row.getUid(),
                    Notification.TYPE_AGENT_WEBHOOK_FAILED, title, body,
                    "agent", row.getAgentId(), "webhook:" + row.getSubscriptionId(),
                    row.getRunId() == null ? row.getTurnId() : row.getRunId()));
        } catch (Exception e) {
            log.warn("[WEBHOOK] 耗尽/暂停通知发送失败: {}", e.getMessage());
        }
    }

    private void releaseThrottled(WebhookDelivery row) {
        deliveryMapper.update(null, new LambdaUpdateWrapper<WebhookDelivery>()
                .eq(WebhookDelivery::getId, row.getId())
                .eq(WebhookDelivery::getStatus, WebhookDelivery.STATUS_SENDING)
                .set(WebhookDelivery::getStatus, WebhookDelivery.STATUS_PENDING)
                .set(WebhookDelivery::getClaimedBy, null)
                .set(WebhookDelivery::getLeaseUntil, null)
                .set(WebhookDelivery::getNextRetryAt, LocalDateTime.now().plusSeconds(5)));
    }

    private void finishTerminal(WebhookDelivery row, String status, String reason,
                                Integer httpStatus, String body) {
        deliveryMapper.update(null, new LambdaUpdateWrapper<WebhookDelivery>()
                .eq(WebhookDelivery::getId, row.getId())
                .set(WebhookDelivery::getStatus, status)
                .set(WebhookDelivery::getLastError, reason)
                .set(WebhookDelivery::getLastStatus, httpStatus)
                .set(WebhookDelivery::getResponseBody, body)
                .set(WebhookDelivery::getFinishTime, LocalDateTime.now())
                .set(WebhookDelivery::getClaimedBy, null)
                .set(WebhookDelivery::getLeaseUntil, null));
    }

    /** 每日清理：成功保留 30 天，失败/耗尽保留 90 天；每批 500 行 */
    public int cleanExpired() {
        LocalDateTime now = LocalDateTime.now();
        int ok = deliveryMapper.deleteFinishedBefore(now.minusDays(KEEP_SUCCESS_DAYS), 500);
        int bad = 0;
        List<WebhookDelivery> oldFailed = deliveryMapper.selectList(
                new LambdaQueryWrapper<WebhookDelivery>()
                        .in(WebhookDelivery::getStatus,
                                WebhookDelivery.STATUS_FAILED, WebhookDelivery.STATUS_EXHAUSTED)
                        .lt(WebhookDelivery::getFinishTime, now.minusDays(KEEP_FAILURE_DAYS))
                        .last("LIMIT 500"));
        for (WebhookDelivery row : oldFailed) {
            bad += deliveryMapper.deleteById(row.getId());
        }
        return ok + bad;
    }

    private Map<String, String> buildHeaders(WebhookDelivery row, WebhookSubscription sub) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("X-Wenqu-Event-Id", row.getEventId() == null ? "" : row.getEventId());
        h.put("X-Wenqu-Delivery-Id", row.getId());
        h.put("X-Wenqu-Attempt", String.valueOf(nz(row.getAttempts()) + 1));
        h.put("X-Wenqu-Timestamp", String.valueOf(java.time.Instant.now().getEpochSecond()));
        if (row.getTurnId() != null && !row.getTurnId().isBlank()){
            h.put("X-Wenqu-Turn-Id", row.getTurnId());
        }
        if (row.getRunId() != null && !row.getRunId().isBlank()){
            h.put("X-Wenqu-Run-Id", row.getRunId());
        }
        return h;
    }

    private String activePrevSecret(WebhookSubscription sub) {
        if (sub.getSecretPrev() == null || sub.getSecretPrev().isBlank()){ return null; }
        if (sub.getSecretPrevExpire() != null && sub.getSecretPrevExpire().isBefore(LocalDateTime.now())){
            return null;
        }
        return decrypt(sub.getSecretPrev());
    }

    private String decrypt(String stored) {
        return WebhookEventPublisher.decrypt(stored);
    }

    public static Map<String, String> decodeCustomHeaders(String json) {
        if (json == null || json.isBlank()){ return Map.of(); }
        try {
            Map<String, Object> parsed = JSON.parseObject(json, Map.class);
            if (parsed == null){ return Map.of(); }
            Map<String, String> out = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : parsed.entrySet()) {
                String key = e.getKey();
                if (key == null || !key.matches("[A-Za-z0-9-]+") || key.isEmpty()){ continue; }
                String value = e.getValue() == null ? null : String.valueOf(e.getValue());
                if (value == null || value.isBlank()){ continue; }
                out.put(key, value.startsWith("jwe:") ? WebhookEventPublisher.decrypt(value.substring(4)) : value);
                if (out.get(key) == null){ out.remove(key); }
            }
            return out;
        } catch (Exception e) {
            log.warn("[WEBHOOK] 自定义请求头解析失败: {}", e.getMessage());
            return Map.of();
        }
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }

    private static String clip(String s, int max) {
        if (s == null){ return null; }
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
