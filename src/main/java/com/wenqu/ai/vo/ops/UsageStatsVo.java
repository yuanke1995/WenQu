package com.wenqu.ai.vo.ops;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

/**
 * 个人用量统计。
 * <p>热力图/趋势/模型占比/用途占比的逐项结构由聚合 SQL 决定，故保持动态行。
 */
@Schema(description = "个人用量统计")
public record UsageStatsVo(
        @Schema(description = "全时段统计卡") Map<String, Object> cards,
        @Schema(description = "近 365 天稀疏日清单（只含有用量的日子）") List<Map<String, Object>> heatmap,
        @Schema(description = "时间范围内每日×模型趋势") Map<String, Object> trend,
        @Schema(description = "模型用量占比（窗口内总量降序，含「其他」与「未记录」）") List<Map<String, Object>> models,
        @Schema(description = "按用途占比（对话问答/子智能体分支/历史压缩/引用自检/记忆提取/智能体咨询）")
        List<Map<String, Object>> kinds) {
}
