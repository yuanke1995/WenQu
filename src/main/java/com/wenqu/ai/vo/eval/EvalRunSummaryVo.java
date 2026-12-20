package com.wenqu.ai.vo.eval;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** 运行摘要（历史行 / 对比两端 / 总览最近一次共用）。 */
public record EvalRunSummaryVo(
        String id,
        String setId,
        Integer setVersion,
        String scopeKbId,
        String triggerKind,
        String status,
        Integer total,
        Integer done,
        Long elapsedMs,
        String warning,
        String error,
        Integer staleExpected,
        Object timedOutGroups,
        String judgeModel,
        LocalDateTime createTime,
        LocalDateTime finishedAt,
        Map<String, Object> metrics,
        List<Map<String, Object>> groups,
        String bestGroupName,
        Map<String, Object> gate,
        Boolean baseline) {
}
