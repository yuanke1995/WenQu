package com.wenqu.ai.vo.eval;

import java.util.List;

/** 用例导出（可再导入的 JSON 内容）。 */
public record EvalExportCasesVo(
        Integer version,
        Object generatedAt,
        String scopeKbId,
        List<EvalExportCaseVo> cases) {
}
