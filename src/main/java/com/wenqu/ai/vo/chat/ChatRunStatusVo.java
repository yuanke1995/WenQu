package com.wenqu.ai.vo.chat;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 会话当前是否有在跑的一轮（刷新/换设备接回前先问一次）。
 * <p>本副本在跑时带 {@code viewers}；轮在别的副本上跑时带 {@code host}——两者互斥，故按非空下发。
 */
@Schema(description = "会话当前运行状态")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ChatRunStatusVo(
        @Schema(description = "是否有本人发起、仍在跑的一轮") boolean running,
        @Schema(description = "轮次 ID（running=false 时不返回）") String turnId,
        @Schema(description = "本轮开始时刻（毫秒时间戳；running=false 时不返回）") Long beganAt,
        @Schema(description = "本副本上的观察者数（仅本副本在跑时返回）") Integer viewers,
        @Schema(description = "跑着这一轮的副本标识（仅轮在别的副本上时返回）") String host) {
}
