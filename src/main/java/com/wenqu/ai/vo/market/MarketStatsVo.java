package com.wenqu.ai.vo.market;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.Map;

/** 作者数据：近 N 天安装趋势 + 最近安装人。 */
@Schema(description = "作者视角的安装数据")
public record MarketStatsVo(
        @Schema(description = "统计天数（7~90）") int days,
        @Schema(description = "按条目 ID 聚合的数据（键=条目 ID）") Map<String, MarketItemStatsVo> byItem) {
}
