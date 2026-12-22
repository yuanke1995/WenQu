package com.wenqu.ai.vo.kb;

import java.util.List;
import java.util.Map;
import io.swagger.v3.oas.annotations.media.Schema;

/** 知识库试检索结果（不调聊天模型；命中结构与参数为动态块）。 */
@Schema(description = "知识库试检索结果（不调聊天模型）")
public record KbProbeVo(
        @Schema(description = "实际检索的问题")
        String query,
        @Schema(description = "结论：hit=有命中 none=无命中")
        String verdict,
        @Schema(description = "命中列表（动态结构：块 id/标题/分数等）")
        List<Map<String, Object>> hits,
        @Schema(description = "融合后的候选条数")
        int recallCount,
        @Schema(description = "重排后的条数")
        int rerankedCount,
        @Schema(description = "被上下文门过滤掉的条数")
        int droppedByGate,
        @Schema(description = "本次请求的 topK")
        int topK,
        @Schema(description = "总耗时（毫秒）")
        long latencyMs,
        @Schema(description = "召回阶段耗时（毫秒）")
        long recallMs,
        @Schema(description = "是否实际执行了重排")
        boolean rerankApplied,
        @Schema(description = "未重排的原因（已重排为空）")
        String rerankSkipReason,
        @Schema(description = "本次生效的门限（minRerank/minFusion）")
        Map<String, Object> thresholds,
        @Schema(description = "本次生效的检索参数（库级参数覆盖后的实际值）")
        Map<String, Object> params,
        @Schema(description = "降级告警（向量部分失败/关键词失败等）")
        List<String> warnings) {
}
