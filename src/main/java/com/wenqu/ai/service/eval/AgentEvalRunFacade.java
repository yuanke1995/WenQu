package com.wenqu.ai.service.eval;

import com.wenqu.ai.model.AgentEvalRun;
import com.wenqu.ai.vo.agenteval.AgentEvalCancelVo;
import com.wenqu.ai.vo.agenteval.AgentEvalRunDetailVo;
import com.wenqu.ai.vo.agenteval.AgentEvalRunPageVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/** 运行域门面：把启动与查询两个子协作者收束为一层，供 {@link AgentEvalService} 单一引用。 */
@Component
@RequiredArgsConstructor
class AgentEvalRunFacade {

    private final AgentEvalRunLauncher launcher;
    private final AgentEvalRunQueryService queryService;

    AgentEvalRun startRun(String agentId, String trigger, List<String> caseIds,
                          boolean allowSideEffects, Integer revision) {
        return launcher.startRun(agentId, trigger, caseIds, allowSideEffects, revision);
    }

    AgentEvalRunPageVo runsOf(String agentId, int page, int size) {
        return queryService.runsOf(agentId, page, size);
    }

    AgentEvalRunDetailVo runDetail(String runId) {
        return queryService.runDetail(runId);
    }

    AgentEvalCancelVo cancelRun(String runId) {
        return queryService.cancelRun(runId);
    }

    int markInterruptedRuns() {
        return queryService.markInterruptedRuns();
    }
}
