package com.wenqu.ai.vo.notify;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** 单台设备的测试推送结果。 */
@Schema(description = "单台设备的测试推送结果")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record WebPushTestResultVo(
        @Schema(description = "设备 User-Agent") String userAgent,
        @Schema(description = "发送结果：sent=已送达 / expired=订阅失效已摘除 / failed=发送失败") String result,
        @Schema(description = "失败原因（仅 failed 时返回）") String error) {
}
