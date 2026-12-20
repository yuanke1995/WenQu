package com.wenqu.ai.vo.market;

import io.swagger.v3.oas.annotations.media.Schema;

/** 版本历史的一行。 */
@Schema(description = "市场条目的一个版本")
public record MarketVersionVo(
        @Schema(description = "版本号") String version,
        @Schema(description = "发布说明（这次改了什么）") String releaseNote,
        @Schema(description = "发布时间（ISO 字符串）") String createTime) {
}
