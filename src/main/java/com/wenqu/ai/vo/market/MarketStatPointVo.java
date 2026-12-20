package com.wenqu.ai.vo.market;

import io.swagger.v3.oas.annotations.media.Schema;

/** 安装趋势的一天。 */
@Schema(description = "安装趋势的一天")
public record MarketStatPointVo(
        @Schema(description = "日期（yyyy-MM-dd）") String date,
        @Schema(description = "当天安装次数") int count) {
}
