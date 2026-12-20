package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;
import java.util.Map;

/** 标签治理扫描结果（最近一次 / 立即扫描共用）。 */
@Schema(description = "标签治理扫描结果（最近一次 / 立即扫描共用）")
public record EvalGovernanceVo(
        @Schema(description = "扫描记录 ID（从未扫描为 null）")
        String id,
        @Schema(description = "作用域知识库（空=全部评估集）")
        String scopeKbId,
        @Schema(description = "状态：done=已完成 empty=无内容可扫 none=从未扫描 error=扫描失败")
        String status,
        @Schema(description = "待处理条目总数")
        int itemCount,
        @Schema(description = "失效 gold 条数")
        int staleCount,
        @Schema(description = "未确认条数")
        int unverifiedCount,
        @Schema(description = "无答案误答条数")
        int falseAnswerCount,
        @Schema(description = "触发人 uid（定时任务为 scheduler）")
        String createdBy,
        @Schema(description = "扫描时刻")
        LocalDateTime createTime,
        @Schema(description = "扫描明细报告（三类清单与统计）")
        Map<String, Object> report) {
}
