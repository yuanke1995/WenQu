package com.wenqu.ai.vo.ops;

/** 巡检历史摘要行（不含逐项 checks）。 */
public record OpsCheckupHistoryRowVo(
        String id,
        String overall,
        String at,
        String trigger,
        Long tookMs,
        Integer failCount,
        Integer warnCount) {
}
