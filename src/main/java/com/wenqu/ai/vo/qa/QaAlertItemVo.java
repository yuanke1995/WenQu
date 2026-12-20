package com.wenqu.ai.vo.qa;

import io.swagger.v3.oas.annotations.media.Schema;

/** 看板告警条目。 */
@Schema(description = "看板告警条目")
public record QaAlertItemVo(
        @Schema(description = "告警键（去重与深链用）") String key,
        @Schema(description = "级别：warn / err") String level,
        @Schema(description = "标题") String title,
        @Schema(description = "说明") String detail) {
}
