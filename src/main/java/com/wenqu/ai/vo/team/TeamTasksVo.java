package com.wenqu.ai.vo.team;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 团队任务看板。 */
@Schema(description = "团队任务看板（节点 + 依赖边）")
public record TeamTasksVo(
        @Schema(description = "任务节点") List<TeamTaskVo> nodes,
        @Schema(description = "任务依赖边") List<TeamTaskEdgeVo> edges) {
}
