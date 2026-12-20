package com.wenqu.ai.vo.team;

import io.swagger.v3.oas.annotations.media.Schema;

/** 团队任务依赖边。 */
@Schema(description = "团队任务依赖边（from 完成后 to 才可领取）")
public record TeamTaskEdgeVo(
        @Schema(description = "前置任务 ID") String from,
        @Schema(description = "后继任务 ID") String to) {
}
