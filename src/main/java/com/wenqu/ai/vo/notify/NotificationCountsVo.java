package com.wenqu.ai.vo.notify;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.Map;

/** 按类型的未读计数。 */
@Schema(description = "按类型的未读通知计数")
public record NotificationCountsVo(
        @Schema(description = "各类型未读数（键=通知类型）") Map<String, Long> counts,
        @Schema(description = "未读总数") long unread) {
}
