package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 用例导出（可再导入的 JSON 内容）。 */
@Schema(description = "用例导出（可再导入的 JSON 内容）")
public record EvalExportCasesVo(
        @Schema(description = "评估集版本号")
        Integer version,
        @Schema(description = "评估集生成时刻")
        Object generatedAt,
        @Schema(description = "评估集作用域知识库（空=全库）")
        String scopeKbId,
        @Schema(description = "用例清单")
        List<EvalExportCaseVo> cases) {
}
