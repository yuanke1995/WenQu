package com.wenqu.ai.vo.ops;

/** 巡检趋势按天聚合点。 */
public record OpsCheckupTrendPointVo(
        String date,
        int runs,
        long fail,
        long warn,
        String overall,
        long avgTookMs) {
}
