package com.wenqu.ai.service.webhook;

import java.time.LocalDateTime;
import org.springframework.stereotype.Component;
import com.wenqu.ai.mapper.WebhookDeliveryMapper;
import com.wenqu.ai.model.WebhookDelivery;
import com.wenqu.ai.model.WebhookSubscription;
import com.wenqu.ai.util.OutboundWebhook;
import lombok.RequiredArgsConstructor;

/** 发送测试投递记录落库（失败只记 WARN，不影响测试响应）。 */
@Component
@RequiredArgsConstructor
public class WebhookTestSupport {

    private final WebhookDeliveryMapper deliveryMapper;

    public record TestDelivery(WebhookSubscription sub, String agentId, String deliveryId,
                               String eventId, String payload, OutboundWebhook.Receipt receipt) {
    }

    public void record(TestDelivery t) {
        WebhookSubscription sub = t.sub();
        String agentId = t.agentId();
        String deliveryId = t.deliveryId();
        String eventId = t.eventId();
        String payload = t.payload();
        OutboundWebhook.Receipt r = t.receipt();
        WebhookDelivery row = new WebhookDelivery();
        row.setId(deliveryId);
        row.setUid(com.wenqu.ai.util.RequestUser.uid());
        row.setAgentId(agentId);
        row.setSubscriptionId(sub.getId());
        row.setEvent(WebhookEventPublisher.EVENT_TEST);
        row.setEventId(eventId);
        row.setUrl(sub.getUrl().trim());
        row.setPayload(payload);
        row.setStatus(r.ok() ? WebhookDelivery.STATUS_SUCCESS : WebhookDelivery.STATUS_FAILED);
        row.setAttempts(1);
        row.setLastStatus(r.status());
        row.setLastError(r.ok() ? null : (r.error() == null ? "HTTP " + r.status() : r.error()));
        row.setResponseBody(r.body());
        row.setDurationMs((int) r.durationMs());
        row.setLastAttemptAt(LocalDateTime.now());
        row.setCreateTime(LocalDateTime.now());
        row.setFinishTime(LocalDateTime.now());
        try {
            deliveryMapper.insert(row);
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger(WebhookTestSupport.class)
                    .warn("[WEBHOOK] 测试投递记录落库失败: {}", e.getMessage());
        }
    }
}
