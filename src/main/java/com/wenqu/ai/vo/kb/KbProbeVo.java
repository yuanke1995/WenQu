package com.wenqu.ai.vo.kb;

import java.util.List;
import java.util.Map;

/** 知识库试检索结果（不调聊天模型；命中结构与参数为动态块）。 */
public record KbProbeVo(
        String query,
        String verdict,
        List<Map<String, Object>> hits,
        int recallCount,
        int rerankedCount,
        int droppedByGate,
        int topK,
        long latencyMs,
        long recallMs,
        boolean rerankApplied,
        String rerankSkipReason,
        Map<String, Object> thresholds,
        Map<String, Object> params,
        List<String> warnings) {
}
