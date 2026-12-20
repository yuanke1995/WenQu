package com.wenqu.ai.vo.schedule;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 手动触发内置任务的结果。
 * <p>被接受时只有 {@code accepted}；被拒时带 {@code reason}，故按非空下发。
 */
@Schema(description = "手动触发内置任务的结果")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ScheduleTriggerVo(
        @Schema(description = "是否已受理（false=被拒，原因见 reason）") boolean accepted,
        @Schema(description = "被拒原因（上一轮仍在执行 / 线程池繁忙）") String reason) {
}
