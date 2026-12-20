package com.wenqu.ai.vo.agenteval;

import java.time.LocalDateTime;

/** 运行摘要（门禁 lastRun / 总览最近回归；可追加 agentName）。 */
public record AgentEvalRunBriefVo(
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
        LocalDateTime finishedAt) {
}
