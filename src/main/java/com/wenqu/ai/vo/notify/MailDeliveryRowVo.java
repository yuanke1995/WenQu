package com.wenqu.ai.vo.notify;

import io.swagger.v3.oas.annotations.media.Schema;

/** 邮件投递台账行。 */
@Schema(description = "邮件投递台账行")
public record MailDeliveryRowVo(
        @Schema(description = "投递记录 ID") String id,
        @Schema(description = "收件人 uid") String uid,
        @Schema(description = "收件地址") String to,
        @Schema(description = "邮件主题") String subject,
        @Schema(description = "触发该邮件的通知类型（无类型为空串）") String type,
        @Schema(description = "投递状态") String status,
        @Schema(description = "已尝试次数") int attempts,
        @Schema(description = "最近一次失败原因（成功为空串）") String lastError,
        @Schema(description = "创建时刻（ISO 字符串）") String createTime) {
}
