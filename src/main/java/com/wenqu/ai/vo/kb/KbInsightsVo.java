package com.wenqu.ai.vo.kb;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Map;

/** 单库洞察。 */
@Schema(description = "单库洞察（健康、覆盖、趋势、Top 文档、未命中、最近活动）")
public record KbInsightsVo(
        @Schema(description = "知识库摘要")
        KbBriefVo kb,
        @Schema(description = "统计窗口天数（1~90）")
        int days,
        @Schema(description = "文档态分布与块规模（动态结构，键随统计口径变化）")
        Map<String, Object> health,
        @Schema(description = "问答覆盖率")
        KbCoverageVo coverage,
        @Schema(description = "按天命中/未命中（按日期正序）")
        List<KbTrendPointVo> trend,
        @Schema(description = "命中次数最多的文档（最多 5 条）")
        List<KbTopDocVo> topDocs,
        @Schema(description = "未命中问题（最多 20 条，按次数倒序）")
        List<KbUnmatchedVo> unmatched,
        @Schema(description = "最近活动（文档更新与图谱构建，最多 6 条）")
        List<KbRecentVo> recent) {
}
