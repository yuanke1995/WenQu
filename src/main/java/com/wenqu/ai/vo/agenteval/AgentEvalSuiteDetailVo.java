package com.wenqu.ai.vo.agenteval;

import java.util.List;
import java.util.Map;

/** 套件与用例视图（无套件时 suite=null）。 */
public record AgentEvalSuiteDetailVo(
        AgentEvalSuiteVo suite,
        List<AgentEvalCaseVo> cases,
        int caseCount,
        Map<String, String> refTitles) {
}
