package com.wenqu.ai.service.eval;

import com.wenqu.ai.vo.agenteval.AgentEvalBaselineVo;
import com.wenqu.ai.vo.agenteval.AgentEvalCompareVo;
import com.wenqu.ai.vo.agenteval.AgentEvalGateVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

/** 质量域门面：把对比/基线与门禁两个子协作者收束为一层，供 {@link AgentEvalService} 单一引用。 */
@Component
@RequiredArgsConstructor
class AgentEvalQualityFacade {

    private final AgentEvalCompareService compareService;
    private final AgentEvalGateService gateService;

    AgentEvalCompareVo compare(String agentId, String runAId, String runBId) {
        return compareService.compare(agentId, runAId, runBId);
    }

    AgentEvalBaselineVo setBaseline(String agentId, String runId) {
        return compareService.setBaseline(agentId, runId);
    }

    AgentEvalGateVo gateStatus(String agentId) {
        return gateService.gateStatus(agentId);
    }

    AgentEvalGateVo gateCheck(String agentId, Map<String, Object> payload) {
        return gateService.gateCheck(agentId, payload);
    }
}
