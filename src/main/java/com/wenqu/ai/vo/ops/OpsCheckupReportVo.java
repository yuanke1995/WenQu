package com.wenqu.ai.vo.ops;

import java.util.List;

/** 一次系统巡检的完整报告。 */
public record OpsCheckupReportVo(
        String id,
        String overall,
        String at,
        String trigger,
        Long tookMs,
        List<OpsCheckupCheckVo> checks,
        Integer failCount,
        Integer warnCount) {
}
