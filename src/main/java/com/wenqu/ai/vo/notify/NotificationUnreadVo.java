package com.wenqu.ai.vo.notify;

import io.swagger.v3.oas.annotations.media.Schema;

/** 未读数。 */
@Schema(description = "未读通知数")
public record NotificationUnreadVo(
        @Schema(description = "未读通知数") long count) {
}
