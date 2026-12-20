package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** 用例表格行（联表标题、失效标记、质量标记、最近一次运行指标）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "用例表格行（联表标题、失效标记、质量标记、最近一次运行指标）")
public record EvalCaseRowVo(
        @Schema(description = "用例 ID")
        String id,
        @Schema(description = "所属评估集 ID")
        String setId,
        @Schema(description = "问题原文")
        String question,
        @Schema(description = "期望命中的知识块 ID")
        List<String> expectedKnowledgeIds,
        @Schema(description = "期望命中的文档 ID")
        List<String> expectedDocIds,
        @Schema(description = "期望命中项的可读标题（知识块与文档合并，missing=已失效）")
        List<EvalExpectedTitleVo> expectedTitles,
        @Schema(description = "已失效的期望块 ID（库里查不到）")
        List<String> staleIds,
        @Schema(description = "备注")
        String note,
        @Schema(description = "标签")
        List<String> tags,
        @Schema(description = "来源：generated=回放生成 manual=手工 feedback=差评回流 import=导入 regression=回归回流 session=会话采样")
        String source,
        @Schema(description = "是否人工确认：1=是 0=否")
        Integer humanVerified,
        @Schema(description = "可答性：answerable_in_scope=范围内可答 unanswerable_in_scope=范围内不可答 out_of_scope=范围外 permission_denied=无权限 false_premise=前提错误")
        String answerability,
        @Schema(description = "期望动作：answer=作答 refuse=拒答")
        String expectedAction,
        @Schema(description = "相关性标注（知识块 ID → 相关度）")
        Object qrels,
        @Schema(description = "标准答案要点")
        List<String> goldFacts,
        @Schema(description = "查看者权限策略（空=不限）")
        String viewerPolicy,
        @Schema(description = "是否待复核：1=是 0=否（待复核不参与运行与门禁）")
        Integer needsReview,
        @Schema(description = "是否启用：1=是 0=否")
        Integer enabled,
        @Schema(description = "质量标记：stale=期望块已失效 verified=已确认 unverified=未确认")
        String quality,
        @Schema(description = "创建时间")
        LocalDateTime createTime,
        @Schema(description = "最近一次运行的 recall@5（无运行记录时不返回）")
        Double lastRecall5,
        @Schema(description = "最近一次运行的首个命中排名（无运行记录时不返回）")
        Integer lastFirstRank) {
}
