package com.wenqu.ai.vo.webhook;

import java.time.LocalDateTime;
import io.swagger.v3.oas.annotations.media.Schema;

/** 外部回调投递记录 VO */
@Schema(description = "外部回调投递记录")
public record WebhookDeliveryVo(
        @Schema(description = "投递 ID") String id,
        @Schema(description = "订阅 ID") String subscriptionId,
        @Schema(description = "事件名") String event,
        @Schema(description = "事件编号（幂等键）") String eventId,
        @Schema(description = "轮次 ID") String turnId,
        @Schema(description = "运行 ID") String runId,
        @Schema(description = "会话 ID") String sessionId,
        @Schema(description = "回调地址") String url,
        @Schema(description = "请求体原文") String payload,
        @Schema(description = "pending / sending / success / failed / exhausted") String status,
        @Schema(description = "已尝试次数") int attempts,
        @Schema(description = "下次重试时刻") LocalDateTime nextRetryAt,
        @Schema(description = "最近 HTTP 状态码") Integer lastStatus,
        @Schema(description = "最近失败原因") String lastError,
        @Schema(description = "最近响应体片段") String responseBody,
        @Schema(description = "最近投递耗时（毫秒）") Integer durationMs,
        @Schema(description = "最近尝试时刻") LocalDateTime lastAttemptAt,
        @Schema(description = "创建时间") LocalDateTime createTime,
        @Schema(description = "终态时间") LocalDateTime finishTime
) {
    public static WebhookDeliveryVo from(com.wenqu.ai.model.WebhookDelivery d) {
        return new WebhookDeliveryVo(d.getId(), d.getSubscriptionId(), d.getEvent(), d.getEventId(),
                d.getTurnId(), d.getRunId(), d.getSessionId(), d.getUrl(), d.getPayload(),
                d.getStatus(),
                d.getAttempts() == null ? 0 : d.getAttempts(), d.getNextRetryAt(),
                d.getLastStatus(), d.getLastError(), d.getResponseBody(), d.getDurationMs(),
                d.getLastAttemptAt(), d.getCreateTime(), d.getFinishTime());
    }
}
