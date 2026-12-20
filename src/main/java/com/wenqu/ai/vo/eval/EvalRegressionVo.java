package com.wenqu.ai.vo.eval;

import java.util.List;

/** 失败样本回归预览/执行结果。 */
public record EvalRegressionVo(
        String runId,
        String group,
        String scopeKbId,
        String setId,
        Integer setVersion,
        int failureCount,
        int created,
        int tagged,
        int alreadyTagged,
        int blocked,
        boolean truncated,
        List<EvalRegressionItemVo> items) {
}
