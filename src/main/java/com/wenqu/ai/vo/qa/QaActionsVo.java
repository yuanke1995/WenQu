package com.wenqu.ai.vo.qa;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 待办队列（三源合一 + 计数）。
 * <p>{@code counts} 的键固定（bad/gap/pool/total/closedThisWeek），值随统计变化。
 */
@Schema(description = "待办队列")
public record QaActionsVo(
        @Schema(description = "统计范围天数（0=全部）") int range,
        @Schema(description = "各类计数") Map<String, Long> counts,
        @Schema(description = "待办行（按时间倒序，最多 30 条）") List<QaActionRowVo> rows,
        @Schema(description = "数据截止时刻") LocalDateTime dataThrough) {
}
