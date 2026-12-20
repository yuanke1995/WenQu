package com.wenqu.ai.vo.notify;

import io.swagger.v3.oas.annotations.media.Schema;

/** 删除/清空通知的结果。 */
@Schema(description = "删除或清空通知的结果")
public record NotificationDeletedVo(
        @Schema(description = "删除的通知条数") int deleted) {
}
