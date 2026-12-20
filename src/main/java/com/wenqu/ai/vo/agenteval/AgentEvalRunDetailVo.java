package com.wenqu.ai.vo.agenteval;

import java.util.List;
import java.util.Map;

/** 运行详情（运行行 + 逐条结果 + 进度 + 期望引用标题对照）。 */
public record AgentEvalRunDetailVo(
        AgentEvalRunVo run,
        List<AgentEvalResultVo> results,
        int done,
        boolean running,
        Map<String, String> refTitles) {
}
