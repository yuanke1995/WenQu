package com.wenqu.ai.vo.notify;

import io.swagger.v3.oas.annotations.media.Schema;

/** 标记已读/未读的结果。 */
@Schema(description = "标记通知读状态的结果")
public record NotificationUpdatedVo(
        @Schema(description = "受影响的通知条数") int updated) {
}
