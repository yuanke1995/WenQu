package com.wenqu.ai.service.webhook;

import java.time.LocalDateTime;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import com.wenqu.ai.model.WebhookDelivery;
import com.wenqu.ai.util.OutboundWebhook;

/** 退避间隔与重试分类测试。 */
class WebhookDeliveryWorkerTest {

    private final WebhookDeliveryWorker worker = new WebhookDeliveryWorker(null, null, null);

    @Test
    void backoffGrowsByStep() {
        LocalDateTime base = LocalDateTime.now();
        long first = java.time.Duration.between(base,
                worker.nextRetryAt(1, new OutboundWebhook.Receipt(500, null))).getSeconds();
        long second = java.time.Duration.between(base,
                worker.nextRetryAt(2, new OutboundWebhook.Receipt(500, null))).getSeconds();
        long last = java.time.Duration.between(base,
                worker.nextRetryAt(5, new OutboundWebhook.Receipt(500, null))).getSeconds();
        assertTrue(first >= 50 && first <= 70, "第一次应在 1 分钟附近: " + first);
        assertTrue(second >= 270 && second <= 330, "第二次应在 5 分钟附近: " + second);
        assertTrue(last >= 19440 && last <= 23760, "最后一次应在 6 小时附近: " + last);
    }

    @Test
    void retryMaxIsSixAttempts() {
        assertEquals(5, WebhookDeliveryWorker.BACKOFF_MINUTES.length);
        assertEquals(10, WebhookDeliveryWorker.PAUSE_AFTER_FAILURES);
    }

    @Test
    void receiptCarriesBodyAndDuration() {
        OutboundWebhook.Receipt r = new OutboundWebhook.Receipt(200, null, "ok", 62L);
        assertTrue(r.ok());
        assertEquals("ok", r.body());
        assertEquals(62L, r.durationMs());
        assertEquals("success", WebhookDelivery.STATUS_SUCCESS);
    }
}
