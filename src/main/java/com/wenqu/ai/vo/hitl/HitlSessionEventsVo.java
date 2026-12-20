package com.wenqu.ai.vo.hitl;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 会话过程事件回放（按轮聚合）。 */
@Schema(description = "会话过程事件回放（按轮聚合）")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record HitlSessionEventsVo(
        @Schema(description = "指定回放的轮次 ID（仅按轮查询时返回）") String turn,
        @Schema(description = "按轮分组的事件") List<HitlEventTurnVo> turns,
        @Schema(description = "扫描到的事件条数") int scanned) {
}
