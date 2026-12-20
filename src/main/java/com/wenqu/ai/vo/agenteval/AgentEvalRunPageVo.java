package com.wenqu.ai.vo.agenteval;

import java.util.List;

/** 运行历史分页。 */
public record AgentEvalRunPageVo(long total, int page, int size, List<AgentEvalRunVo> rows) {
}
