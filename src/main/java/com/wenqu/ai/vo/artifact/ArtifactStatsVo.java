package com.wenqu.ai.vo.artifact;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.Map;

/** 「我的产物」概览统计（全局口径，不随列表筛选变化）。 */
@Schema(description = "我的产物概览统计")
public record ArtifactStatsVo(
        @Schema(description = "产物总数") int count,
        @Schema(description = "总占用字节数") long totalSize,
        @Schema(description = "7 天内将被清理的数量") int expiring7,
        @Schema(description = "30 天内将被清理的数量") int expiring30,
        @Schema(description = "本月新增数量") int monthAdded,
        @Schema(description = "按类型分组的数量（键：page/doc/sheet/image/code/archive/other）") Map<String, Integer> byKind) {
}
