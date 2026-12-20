package com.wenqu.ai.vo.qa;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** 看板阈值告警。 */
@Schema(description = "看板阈值告警")
public record QaAlertsVo(
        @Schema(description = "本轮是否有告警触发") boolean triggered,
        @Schema(description = "触发的告警") List<QaAlertItemVo> items,
        @Schema(description = "生效阈值（noHitRate/likeRate/minQaSamples/minFeedbackSamples）")
        Map<String, Object> thresholds,
        @Schema(description = "统计窗口天数") int windowDays,
        @Schema(description = "检查时刻") LocalDateTime checkedAt) {
}
