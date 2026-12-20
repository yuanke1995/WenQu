package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 总览待处理分类。 */
@Schema(description = "总览待处理分类（各取前 10 条）")
public record EvalOverviewIssuesVo(
        @Schema(description = "落空题（首个命中排名为 0）")
        List<EvalIssueRowVo> miss,
        @Schema(description = "低相关题（0<recall@5<0.5）")
        List<EvalIssueRowVo> low,
        @Schema(description = "期望块已失效的用例")
        List<EvalCaseRowVo> stale,
        @Schema(description = "未人工确认的用例数")
        int unverifiedCount) {
}
