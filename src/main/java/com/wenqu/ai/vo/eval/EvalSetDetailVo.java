package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/** 评估集详情（质量统计 + 可选用例行）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "评估集详情（质量统计 + 可选逐题行）")
public record EvalSetDetailVo(
        @Schema(description = "评估集（无评估集为 null）")
        EvalSetVo set,
        @Schema(description = "用例行（仅详情接口填充）")
        List<EvalCaseRowVo> cases,
        @Schema(description = "用例总数")
        int caseCount,
        @Schema(description = "已人工确认数")
        int verifiedCount,
        @Schema(description = "已确认数")
        int confirmedCount,
        @Schema(description = "可运行数")
        int runnableCount,
        @Schema(description = "可评测数")
        int evaluableCount,
        @Schema(description = "待复核数")
        int reviewCount,
        @Schema(description = "未人工确认数")
        int weakCount,
        @Schema(description = "有期望块的用例数")
        int withExpectedCount,
        @Schema(description = "已失效的期望块数")
        int staleExpected,
        @Schema(description = "评估集质量分（0~100）")
        int qualityScore) {
}
