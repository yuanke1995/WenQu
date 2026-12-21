package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 评估用例列表查询参数包：评估集范围、筛选与分页。 */
@Schema(description = "评估用例列表查询条件")
public record CaseListQuery(
        @Schema(description = "评估集 id") String setId,
        @Schema(description = "库范围 id") String scopeKbId,
        @Schema(description = "筛选：all/fallthrough/lowRelevance/stale/pending/disabled") String filter,
        @Schema(description = "关键词") String keyword,
        @Schema(description = "页码") int page,
        @Schema(description = "每页条数") int size) {
}
