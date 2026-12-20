package com.wenqu.ai.vo.eval;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;

/** 答案级评测进度与最近报告（按分支省略）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record EvalAnswerStatusVo(
        boolean running,
        Map<String, Object> progress,
        Map<String, Object> report,
        List<Object> history) {
}
