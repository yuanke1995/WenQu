package com.wenqu.ai.vo.notify;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 订阅推送的结果。 */
@Schema(description = "订阅推送的结果")
public record WebPushSubscribeVo(
        @Schema(description = "是否已订阅（恒为 true）") boolean subscribed,
        @Schema(description = "订阅后的设备清单") List<WebPushDeviceVo> devices) {
}
