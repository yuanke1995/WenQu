package com.wenqu.ai.vo.agenteval;

/** 两次运行逐用例对比行。 */
public record AgentEvalCompareRowVo(
        String caseId,
        String question,
        Double aScore,
        Double bScore,
        Double delta,
        boolean aPassed,
        boolean bPassed,
        String verdict,
        String note) {
}
