package com.wenqu.ai.vo.apikey;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

/**
 * 开放 API 漏斗洞察（签发 → 首调 → 留存）。
 * <p>逐日/逐端点/逐 Key 明细的字段由查询结果决定，故保持动态行。
 */
@Schema(description = "开放 API 漏斗洞察")
public record ApiKeyInsightsVo(
        @Schema(description = "统计天数") int days,
        @Schema(description = "统计起始日期") String since,
        @Schema(description = "统计结束日期") String until,
        @Schema(description = "Key 签发与首调/留存汇总") Map<String, Object> keySummary,
        @Schema(description = "调用量与成功率汇总") Map<String, Object> calls,
        @Schema(description = "逐日明细") List<Map<String, Object>> daily,
        @Schema(description = "失败原因分布") List<Map<String, Object>> reasons,
        @Schema(description = "状态码分布") List<Map<String, Object>> statuses,
        @Schema(description = "端点调用分布") List<Map<String, Object>> endpoints,
        @Schema(description = "逐 Key 明细（键=Key ID）") Map<String, Object> perKey) {
}
