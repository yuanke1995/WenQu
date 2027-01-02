package com.wenqu.ai.vo.webhook;

import io.swagger.v3.oas.annotations.media.Schema;

/** 外部回调发送测试结果 VO */
@Schema(description = "外部回调发送测试结果")
public record WebhookTestResultVo(
        @Schema(description = "HTTP 状态码（0=传输层失败）") int status,
        @Schema(description = "失败原因") String error,
        @Schema(description = "耗时（毫秒）") long durationMs,
        @Schema(description = "签名头（脱敏展示）") String signature
) {
    public boolean ok() {
        return error == null && status >= 200 && status < 300;
    }
}
