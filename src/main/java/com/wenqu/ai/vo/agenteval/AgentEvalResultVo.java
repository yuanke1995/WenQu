package com.wenqu.ai.vo.agenteval;

import io.swagger.v3.oas.annotations.media.Schema;
import com.wenqu.ai.model.AgentEvalResult;

import java.time.LocalDateTime;

/** 逐条评测结果视图（answer/sources/toolCalls 保持原 JSON 文本）。 */
@Schema(description = "逐条评测结果视图")
public record AgentEvalResultVo(
        @Schema(description = "结果行 ID")
        String id,
        @Schema(description = "运行 ID")
        String runId,
        @Schema(description = "用例 ID")
        String caseId,
        @Schema(description = "问题原文")
        String question,
        @Schema(description = "被测智能体的回答全文")
        String answer,
        @Schema(description = "引用来源（JSON 文本）")
        String sources,
        @Schema(description = "工具调用记录（JSON 文本）")
        String toolCalls,
        @Schema(description = "检索召回分（0~1；不评测召回时为 null）")
        Double recall,
        @Schema(description = "忠实度分（回答是否忠于引用）")
        Double faithfulness,
        @Schema(description = "相关性分（回答是否切题）")
        Double relevance,
        @Schema(description = "评判说明")
        String judgeNote,
        @Schema(description = "评判方式")
        String judgeMode,
        @Schema(description = "综合得分（0~100）")
        Double score,
        @Schema(description = "是否通过：1=是 0=否")
        Integer passed,
        @Schema(description = "失败原因（通过时为 null）")
        String failureReason,
        @Schema(description = "本题耗时（毫秒）")
        Long latencyMs,
        @Schema(description = "本题消耗 tokens")
        Long tokens,
        @Schema(description = "创建时间")
        LocalDateTime createTime) {

    public static AgentEvalResultVo from(AgentEvalResult r) {
        if (r == null){ return null; }
        return new AgentEvalResultVo(r.getId(), r.getRunId(), r.getCaseId(), r.getQuestion(), r.getAnswer(),
                r.getSources(), r.getToolCalls(), r.getRecall(), r.getFaithfulness(), r.getRelevance(),
                r.getJudgeNote(), r.getJudgeMode(), r.getScore(), r.getPassed(), r.getFailureReason(),
                r.getLatencyMs(), r.getTokens(), r.getCreateTime());
    }
}
