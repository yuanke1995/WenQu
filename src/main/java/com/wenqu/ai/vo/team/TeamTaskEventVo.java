package com.wenqu.ai.vo.team;

import io.swagger.v3.oas.annotations.media.Schema;

/** 团队任务事件（时间线一行）。 */
@Schema(description = "团队任务事件（时间线一行）")
public record TeamTaskEventVo(
        @Schema(description = "事件类型") String kind,
        @Schema(description = "事件详情") String detail,
        @Schema(description = "发生时刻（ISO 字符串；取不到为空串）") String at) {
}
