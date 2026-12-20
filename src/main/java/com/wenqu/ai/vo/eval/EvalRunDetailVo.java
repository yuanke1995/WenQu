package com.wenqu.ai.vo.eval;

import java.util.List;
import java.util.Map;

/** 运行详情（运行行 + 组摘要 + 分群 + 进度 + 门禁 + 期望块标题对照）。 */
public record EvalRunDetailVo(
        EvalRunEntityVo run,
        EvalSetVo set,
        List<Map<String, Object>> groups,
        Map<String, Object> metrics,
        Map<String, Object> segments,
        Object timedOutGroups,
        Map<String, Object> progress,
        Map<String, Object> gate,
        Map<String, Object> refTitles,
        Integer done,
        Integer total) {
}
