package com.wenqu.ai.vo.eval;

import java.util.List;

/** 用例分页视图（无评估集时 set/counts 为空形态）。 */
public record EvalCasePageVo(
        long total,
        int page,
        int size,
        List<EvalCaseRowVo> rows,
        EvalSetVo set,
        Object counts) {
}
