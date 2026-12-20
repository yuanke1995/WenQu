package com.wenqu.ai.vo.config;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 配置三处登记的对账结果（schema 定义 / defaults 出厂值 / 库里那行）。 */
@Schema(description = "配置对账结果（schema / defaults / 库行 三处比对）")
public record ConfigDriftVo(
        @Schema(description = "出厂默认键总数") int liveKeys,
        @Schema(description = "schema 有定义但 defaults 没有（错位：该项读不到出厂值）") List<String> definedNotInDefaults,
        @Schema(description = "defaults 有但库里没有行（按出厂默认生效）") List<String> defaultsWithoutRow,
        @Schema(description = "库里存了非法值的项（含双加密等）") List<String> invalidStoredValues,
        @Schema(description = "放宽批次键的 schema def 与 defaults 字面量不一致的项") List<String> relaxedDefMismatch) {
}
