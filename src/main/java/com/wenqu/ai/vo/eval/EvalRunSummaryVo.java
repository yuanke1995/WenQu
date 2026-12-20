package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** 运行摘要（历史行 / 对比两端 / 总览最近一次共用）。 */
@Schema(description = "运行摘要（历史行 / 对比两端 / 总览最近一次共用）")
public record EvalRunSummaryVo(
        @Schema(description = "运行 ID")
        String id,
        @Schema(description = "评估集 ID")
        String setId,
        @Schema(description = "评估集版本号")
        Integer setVersion,
        @Schema(description = "作用域知识库")
        String scopeKbId,
        @Schema(description = "触发方式：manual=手动 scheduled=定时")
        String triggerKind,
        @Schema(description = "状态：running/succeeded/partial/failed/cancelled")
        String status,
        @Schema(description = "总用例数")
        Integer total,
        @Schema(description = "已完成用例数")
        Integer done,
        @Schema(description = "总耗时（毫秒）")
        Long elapsedMs,
        @Schema(description = "告警说明")
        String warning,
        @Schema(description = "失败原因")
        String error,
        @Schema(description = "已失效的期望块数")
        Integer staleExpected,
        @Schema(description = "超时的参数组")
        Object timedOutGroups,
        @Schema(description = "评判模型引用")
        String judgeModel,
        @Schema(description = "创建时间")
        LocalDateTime createTime,
        @Schema(description = "结束时刻")
        LocalDateTime finishedAt,
        @Schema(description = "整体指标")
        Map<String, Object> metrics,
        @Schema(description = "参数组摘要")
        List<Map<String, Object>> groups,
        @Schema(description = "recall@5 最高的参数组名")
        String bestGroupName,
        @Schema(description = "门禁结果（未评估为 null）")
        Map<String, Object> gate,
        @Schema(description = "是否为基线运行（仅历史列表返回该键）")
        Boolean baseline) {
}
