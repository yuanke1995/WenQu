package com.wenqu.ai.vo.notify;

import io.swagger.v3.oas.annotations.media.Schema;

/** 邮件通道测试结果。 */
@Schema(description = "邮件通道测试结果")
public record MailTestVo(
        @Schema(description = "测试邮件收件地址") String to) {
}
