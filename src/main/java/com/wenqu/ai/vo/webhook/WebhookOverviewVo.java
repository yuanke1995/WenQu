package com.wenqu.ai.vo.webhook;

import io.swagger.v3.oas.annotations.media.Schema;

/** 外部回调健康概览 VO */
@Schema(description = "外部回调健康概览")
public record WebhookOverviewVo(
        @Schema(description = "订阅总数") int totalSubscriptions,
        @Schema(description = "启用订阅数") int enabledSubscriptions,
        @Schema(description = "暂停订阅数") int pausedSubscriptions,
        @Schema(description = "最近 24 小时送达次数") long success24h,
        @Schema(description = "最近 24 小时总投递次数") long total24h,
        @Schema(description = "待重试投递数") int pendingDeliveries
) {
}
