package com.wenqu.ai.vo.market;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 版本历史 + 装后新增说明。 */
@Schema(description = "市场条目的版本历史")
public record MarketVersionsVo(
        @Schema(description = "全部版本（新→旧）") List<MarketVersionVo> items,
        @Schema(description = "已装版本之后的新版本（未匹配到已装版本时等于全部）") List<MarketVersionVo> newItems,
        @Schema(description = "是否在版本历史里匹配到了已装版本的指纹") boolean matched) {
}
