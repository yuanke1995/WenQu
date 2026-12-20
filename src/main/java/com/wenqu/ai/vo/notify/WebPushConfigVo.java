package com.wenqu.ai.vo.notify;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** Web Push 配置与已订阅设备。 */
@Schema(description = "Web Push 配置与已订阅设备")
public record WebPushConfigVo(
        @Schema(description = "服务端 VAPID 密钥是否已配置") boolean configured,
        @Schema(description = "推送总闸是否开启（密钥未配置时恒为 false）") boolean enabled,
        @Schema(description = "给浏览器的 applicationServerKey（密钥未配置为 null）") String publicKey,
        @Schema(description = "本账号已订阅的设备") List<WebPushDeviceVo> devices) {
}
