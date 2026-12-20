package com.wenqu.ai.vo.kb;

import java.util.List;
import java.util.Map;

/** 单库洞察。 */
public record KbInsightsVo(
        KbBriefVo kb,
        int days,
        Map<String, Object> health,
        KbCoverageVo coverage,
        List<KbTrendPointVo> trend,
        List<KbTopDocVo> topDocs,
        List<KbUnmatchedVo> unmatched,
        List<KbRecentVo> recent) {
}
