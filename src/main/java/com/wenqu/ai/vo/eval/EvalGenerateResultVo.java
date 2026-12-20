package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 生成评估集的结果（详情 + 本次生成统计 + 版本信息）。 */
@Schema(description = "生成评估集的结果（详情 + 本次生成统计）")
public record EvalGenerateResultVo(
        @Schema(description = "新生成的评估集")
        EvalSetVo set,
        @Schema(description = "用例行")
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
        @Schema(description = "已失效的期望块数（生成时剔除）")
        int staleExpected,
        @Schema(description = "评估集质量分（0~100）")
        int qualityScore,
        @Schema(description = "本次生成的用例数")
        int generated,
        @Schema(description = "参与回放的引用消息数")
        int sourceMessages,
        @Schema(description = "评估集版本号")
        Integer version,
        @Schema(description = "生成时刻")
        Object generatedAt,
        @Schema(description = "来源（generated）")
        String source) {
}
