package com.wenqu.ai.vo.eval;

import java.util.List;
import java.util.Map;

/** 逐题结果分页（含该组名与期望块标题对照）。 */
public record EvalResultsPageVo(
        long total,
        int page,
        int size,
        String group,
        List<EvalResultRowVo> rows,
        Map<String, Object> refTitles) {
}
