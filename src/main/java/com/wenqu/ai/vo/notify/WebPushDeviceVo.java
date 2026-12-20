package com.wenqu.ai.vo.notify;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** 一台已订阅的推送设备。 */
@Schema(description = "已订阅的推送设备")
public record WebPushDeviceVo(
        @Schema(description = "设备 User-Agent（浏览器与系统标识）") String userAgent,
        @Schema(description = "连续发送失败次数（达阈值后订阅被摘除）") Integer failCount,
        @Schema(description = "订阅时刻") LocalDateTime createTime,
        @Schema(description = "最近更新时刻") LocalDateTime updateTime) {
}
