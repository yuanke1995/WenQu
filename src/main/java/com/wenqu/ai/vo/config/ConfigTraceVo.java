package com.wenqu.ai.vo.config;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 配置来源追踪（对账结果 + 逐键明细）。 */
@Schema(description = "配置来源追踪")
public record ConfigTraceVo(
        @Schema(description = "出厂默认键总数") int liveKeys,
        @Schema(description = "schema 有定义但 defaults 没有的项") List<String> definedNotInDefaults,
        @Schema(description = "defaults 有但库里没有行的项") List<String> defaultsWithoutRow,
        @Schema(description = "库里存了非法值的项") List<String> invalidStoredValues,
        @Schema(description = "放宽批次键的 schema def 与 defaults 不一致的项") List<String> relaxedDefMismatch,
        @Schema(description = "逐键来源明细") List<ConfigItemVo> items) {
}
