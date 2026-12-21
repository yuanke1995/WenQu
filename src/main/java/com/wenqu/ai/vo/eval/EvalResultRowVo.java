package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 逐题结果行（明细与对比共用；JSON 列已解析为结构）。 */
@Schema(description = "逐题结果行（明细与对比共用）")
public record EvalResultRowVo(
        @Schema(description = "结果行 ID")
        String id,
        @Schema(description = "参数组名")
        String groupName,
        @Schema(description = "参数组模式：normal=单路 multi=多路")
        String groupMode,
        @Schema(description = "用例 ID")
        String caseId,
        @Schema(description = "问题原文")
        String question,
        @Schema(description = "可答性")
        String answerability,
        @Schema(description = "期望动作")
        String expectedAction,
        @Schema(description = "期望命中的块 ID（已解析）")
        Object expectedIds,
        @Schema(description = "命中列表（已解析：块 id/文档/标题/分数）")
        Object hits,
        @Schema(description = "各 k 的 recall（已解析：recall@5/recall@10 等）")
        Object recallAtK,
        @Schema(description = "MRR（平均倒数排名）")
        Double mrr,
        @Schema(description = "首个命中排名（0=未命中）")
        Integer firstRank,
        @Schema(description = "期望块数")
        Integer expectedCount,
        @Schema(description = "命中块数")
        Integer hitCount,
        @Schema(description = "评判结论：1=足以回答 0=不足（未启用评判为 null）")
        Integer judgeCovered,
        @Schema(description = "评判说明")
        String judgeNote,
        @Schema(description = "本题执行错误（成功为 null）")
        String error,
        @Schema(description = "本题耗时（毫秒）")
        Long latencyMs) {
}
