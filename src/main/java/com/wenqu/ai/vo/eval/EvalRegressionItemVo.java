package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 失败样本回归条目（预览与执行共用）。 */
@Schema(description = "失败样本回归条目（预览与执行共用）")
public record EvalRegressionItemVo(
        @Schema(description = "原运行中的用例 ID")
        String caseId,
        @Schema(description = "问题原文")
        String question,
        @Schema(description = "可答性")
        String answerability,
        @Schema(description = "期望动作")
        String expectedAction,
        @Schema(description = "失败类型：miss=落空 low=低相关 falseAnswer=无答案误答")
        String failureKind,
        @Schema(description = "原运行的 recall@5")
        Double recall5,
        @Schema(description = "命中块数")
        int hitCount,
        @Schema(description = "期望块数")
        int expectedCount,
        @Schema(description = "处理状态：create=将新建 tag=将打标 taggedNow=本次已打标 alreadyTagged=已有回归标 blocked=不可处理")
        String status,
        @Schema(description = "处理告警（如标签不完整）")
        String warning,
        @Schema(description = "回归集中已存在的同问题用例 ID")
        String existingCaseId,
        @Schema(description = "是否可勾选处理")
        boolean selectable) {
}
