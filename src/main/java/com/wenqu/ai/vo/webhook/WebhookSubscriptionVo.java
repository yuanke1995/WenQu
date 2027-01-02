package com.wenqu.ai.vo.webhook;

import java.time.LocalDateTime;
import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 外部回调订阅 VO（密钥永不回显） */
@Schema(description = "外部回调订阅")
public record WebhookSubscriptionVo(
        @Schema(description = "订阅 ID") String id,
        @Schema(description = "所属智能体 ID") String agentId,
        @Schema(description = "订阅名称") String name,
        @Schema(description = "回调地址") String url,
        @Schema(description = "是否已配置签名密钥") boolean secretSet,
        @Schema(description = "密钥最近更新时间") LocalDateTime secretUpdatedAt,
        @Schema(description = "订阅的事件名") List<String> events,
        @Schema(description = "额外放开的来源") List<String> sources,
        @Schema(description = "是否启用") boolean enabled,
        @Schema(description = "active / paused") String status,
        @Schema(description = "暂停原因") String pausedReason,
        @Schema(description = "连续失败次数") int consecutiveFailures,
        @Schema(description = "最近送达时刻") LocalDateTime lastSuccessAt,
        @Schema(description = "最近失败时刻") LocalDateTime lastFailureAt,
        @Schema(description = "是否配置了自定义请求头") boolean customHeadersSet
) {
    public static WebhookSubscriptionVo from(com.wenqu.ai.model.WebhookSubscription s) {
        var set = com.wenqu.ai.service.webhook.WebhookEventPublisher.readSet(s.getEvents());
        return new WebhookSubscriptionVo(s.getId(), s.getAgentId(), s.getName(), s.getUrl(),
                s.isSecretSet(), s.getSecretUpdatedAt(), set.stream().toList(),
                com.wenqu.ai.service.webhook.WebhookEventPublisher.readSources(s.getFilters()).stream().toList(),
                java.lang.Integer.valueOf(1).equals(s.getEnabled()), s.getStatus(), s.getPausedReason(),
                s.getConsecutiveFailures() == null ? 0 : s.getConsecutiveFailures(),
                s.getLastSuccessAt(), s.getLastFailureAt(),
                s.getCustomHeaders() != null && !s.getCustomHeaders().isBlank());
    }
}
