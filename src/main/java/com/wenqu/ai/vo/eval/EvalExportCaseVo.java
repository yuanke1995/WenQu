package com.wenqu.ai.vo.eval;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 用例导出条目（与导入格式同形，可再次导入）。 */
@Schema(description = "用例导出条目（与导入格式同形，可再次导入）")
public record EvalExportCaseVo(
        @Schema(description = "问题原文")
        String question,
        @Schema(description = "期望命中的知识块 ID")
        List<String> expectedKnowledgeIds,
        @Schema(description = "期望命中的文档 ID")
        List<String> expectedDocIds,
        @Schema(description = "备注")
        String note,
        @Schema(description = "标签")
        List<String> tags,
        @Schema(description = "来源")
        String source,
        @Schema(description = "是否人工确认：1=是 0=否")
        Integer humanVerified,
        @Schema(description = "可答性：answerable_in_scope/unanswerable_in_scope/out_of_scope"
                + "/permission_denied/false_premise")
        String answerability,
        @Schema(description = "期望动作：answer/refuse")
        String expectedAction,
        @Schema(description = "标准答案要点")
        List<String> goldFacts,
        @Schema(description = "相关性标注")
        Object qrels,
        @Schema(description = "查看者权限策略")
        String viewerPolicy,
        @Schema(description = "是否待复核：1=是 0=否")
        Integer needsReview) {
}
