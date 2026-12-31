package com.wenqu.ai.vo.quota;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 429 拒绝详情页汇总：近 N 天总数、今日拒绝与主维度、受影响主体与最多主体、按日柱状序列。 */
@Schema(description = "429 拒绝详情汇总")
public record QuotaDenialOverviewVo(
        @Schema(description = "统计窗口天数")
        int days,
        @Schema(description = "近 N 天拒绝总数")
        long total,
        @Schema(description = "今日拒绝次数")
        long today,
        @Schema(description = "今日拒绝最多的维度（无拒绝为 null）")
        String todayTopDimension,
        @Schema(description = "受影响主体数（按 API Key 去重）")
        int affectedSubjects,
        @Schema(description = "拒绝最多的主体名称（无 Key 来源为 null）")
        String topSubjectName,
        @Schema(description = "拒绝最多的主体次数")
        long topSubjectCalls,
        @Schema(description = "按日拒绝次数（含无拒绝的 0 值日，按日期升序）")
        List<QuotaDenialDayVo> daily
) {
}
