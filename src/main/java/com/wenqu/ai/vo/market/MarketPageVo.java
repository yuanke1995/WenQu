package com.wenqu.ai.vo.market;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 市场列表分页结果（含页签计数）。 */
@Schema(description = "市场列表分页结果")
public record MarketPageVo(
        @Schema(description = "本页条目") List<MarketItemVo> items,
        @Schema(description = "符合筛选条件的总条数") long total,
        @Schema(description = "当前页码（1 起）") int page,
        @Schema(description = "每页条数") int pageSize,
        @Schema(description = "页签计数") MarketCountsVo counts) {
}
