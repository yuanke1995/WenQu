package com.wenqu.ai.vo.webhook;

import java.time.LocalDateTime;
import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 外部回调投递详情 VO */
@Schema(description = "外部回调投递详情")
public record WebhookDeliveryDetailVo(
        @Schema(description = "投递记录") WebhookDeliveryVo delivery,
        @Schema(description = "尝试时间线") List<WebhookAttemptVo> attempts
) {
    /** 单次尝试记录 */
    @Schema(description = "单次投递尝试")
    public record WebhookAttemptVo(
            @Schema(description = "第几次尝试") int attempt,
            @Schema(description = "HTTP 状态码") Integer status,
            @Schema(description = "失败原因") String error,
            @Schema(description = "耗时（毫秒）") Integer durationMs
    ) {
    }

    /** 最近一次尝试时刻（从 delivery 读取由前端展示） */
    public LocalDateTime lastAttemptAt() {
        return delivery == null ? null : delivery.lastAttemptAt();
    }
}
