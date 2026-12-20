package com.wenqu.ai.vo.eval;

import java.time.LocalDateTime;

/** 总览趋势点（按运行时间正序）。 */
public record EvalTrendPointVo(
        String runId,
        LocalDateTime time,
        String status,
        String trigger,
        Object recall5,
        Object mrr,
        Object hitRate,
        Object ndcg10) {
}
