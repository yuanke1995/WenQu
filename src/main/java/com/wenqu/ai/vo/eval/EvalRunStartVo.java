package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 启动异步运行的结果。 */
@Schema(description = "启动异步运行的结果")
public record EvalRunStartVo(
        @Schema(description = "新建运行 ID（用于轮询 /runs/{id}）")
        String runId,
        @Schema(description = "实际参与运行的用例数")
        long caseCount,
        @Schema(description = "被跳过的用例数（待复核/停用）")
        int skippedCount,
        @Schema(description = "参数组数")
        int groupCount,
        @Schema(description = "总任务数（用例数 × 组数）")
        Integer total,
        @Schema(description = "是否启用了答案充分性评判")
        boolean includeJudge,
        @Schema(description = "作用域知识库（空=全库）")
        String scopeKbId) {
}
