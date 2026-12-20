package com.wenqu.ai.vo.market;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 我安装的（分页 + 页签计数）。 */
@Schema(description = "我安装的市场条目分页结果")
public record MarketInstalledPageVo(
        @Schema(description = "本页条目") List<MarketItemVo> items,
        @Schema(description = "符合条件的总条数") int total,
        @Schema(description = "当前页码（1 起）") int page,
        @Schema(description = "每页条数") int pageSize,
        @Schema(description = "页签计数") MarketCountsVo counts) {
}
