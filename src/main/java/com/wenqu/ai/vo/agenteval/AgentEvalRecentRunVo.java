package com.wenqu.ai.vo.agenteval;

import java.time.LocalDateTime;

/** 总览「最近回归」行：运行摘要 + 智能体名。 */
public record AgentEvalRecentRunVo(
        String id,
        String status,
        Double passRate,
        Integer passed,
        Integer total,
        Double avgScore,
        Long avgLatencyMs,
        Integer agentVersion,
        Integer agentRevision,
        String overrideFingerprint,
        String trigger,
        LocalDateTime startedAt,
        LocalDateTime finishedAt,
        String agentName) {
}
