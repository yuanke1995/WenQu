package com.wenqu.ai.vo.market;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 可更新清单。 */
@Schema(description = "已装条目的可更新清单")
public record MarketUpdatesVo(
        @Schema(description = "可更新条目") List<MarketItemVo> items,
        @Schema(description = "可更新条数") int count) {
}
