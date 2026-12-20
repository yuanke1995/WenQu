package com.wenqu.ai.vo.eval;

/** 启动异步运行的结果。 */
public record EvalRunStartVo(
        String runId,
        long caseCount,
        int skippedCount,
        int groupCount,
        Integer total,
        boolean includeJudge,
        String scopeKbId) {
}
