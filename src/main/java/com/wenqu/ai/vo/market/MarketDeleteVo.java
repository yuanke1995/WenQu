package com.wenqu.ai.vo.market;

import io.swagger.v3.oas.annotations.media.Schema;

/** 删除市场条目的结果。 */
@Schema(description = "删除市场条目的结果")
public record MarketDeleteVo(
        @Schema(description = "被删除的条目 ID") String id) {
}
