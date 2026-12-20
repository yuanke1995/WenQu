package com.wenqu.ai.vo.notify;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 退订推送的结果。 */
@Schema(description = "退订推送的结果")
public record WebPushUnsubscribeVo(
        @Schema(description = "摘除的订阅数") int removed,
        @Schema(description = "退订后的设备清单") List<WebPushDeviceVo> devices) {
}
