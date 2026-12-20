package com.wenqu.ai.vo.eval;

import java.util.List;

/** 运行历史分页。 */
public record EvalRunPageVo(long total, int page, int size, List<EvalRunSummaryVo> rows, EvalSetVo set) {
}
