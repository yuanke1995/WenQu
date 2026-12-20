package com.wenqu.ai.vo.market;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 单个条目的安装统计。 */
@Schema(description = "单个市场条目的安装统计")
public record MarketItemStatsVo(
        @Schema(description = "统计窗口内的安装总数") int count30,
        @Schema(description = "逐日安装数") List<MarketStatPointVo> series,
        @Schema(description = "最近安装人（去重，最多 5 位）") List<MarketRecentInstallerVo> recent) {
}
