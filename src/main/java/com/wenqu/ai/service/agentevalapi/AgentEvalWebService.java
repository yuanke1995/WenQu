package com.wenqu.ai.service.agentevalapi;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.AgentEvalBaselineRequest;
import com.wenqu.ai.dto.AgentEvalCasesRequest;
import com.wenqu.ai.dto.AgentEvalGateRequest;
import com.wenqu.ai.dto.AgentEvalGenerateRequest;
import com.wenqu.ai.dto.AgentEvalRunRequest;
import com.wenqu.ai.dto.AgentEvalSuiteRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.AgentEvalRun;
import com.wenqu.ai.service.eval.AgentEvalService;
import com.wenqu.ai.vo.agenteval.AgentEvalBaselineVo;
import com.wenqu.ai.vo.agenteval.AgentEvalCancelVo;
import com.wenqu.ai.vo.agenteval.AgentEvalCaseMutationVo;
import com.wenqu.ai.vo.agenteval.AgentEvalCompareVo;
import com.wenqu.ai.vo.agenteval.AgentEvalGateVo;
import com.wenqu.ai.vo.agenteval.AgentEvalGenerateVo;
import com.wenqu.ai.vo.agenteval.AgentEvalRunDetailVo;
import com.wenqu.ai.vo.agenteval.AgentEvalRunPageVo;
import com.wenqu.ai.vo.agenteval.AgentEvalRunVo;
import com.wenqu.ai.vo.agenteval.AgentEvalSuiteDetailVo;
import com.wenqu.ai.vo.agenteval.AgentEvalSuiteVo;
import com.wenqu.ai.vo.agenteval.AgentEvalSummaryVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.function.Supplier;

/** 智能体评测与发布门禁接口编排：DTO 解包与 BizException 统一包络。 */
@Service
@RequiredArgsConstructor
public class AgentEvalWebService {

    private final AgentEvalService agentEvalService;

    public ResultJson<AgentEvalSummaryVo> summary() {
        return ResultJson.ok(agentEvalService.summary());
    }

    public ResultJson<AgentEvalSuiteDetailVo> suite(String agentId) {
        return safe(() -> agentEvalService.suiteDetail(agentId));
    }

    public ResultJson<AgentEvalSuiteVo> saveSuite(String agentId, AgentEvalSuiteRequest body) {
        return safe(() -> AgentEvalSuiteVo.from(
                agentEvalService.saveSuite(agentId, body == null ? null : body.toMap())));
    }

    public ResultJson<AgentEvalCaseMutationVo> mutateCases(String agentId, AgentEvalCasesRequest body) {
        return safe(() -> agentEvalService.mutateCases(agentId, body == null ? null : body.toJson()));
    }

    public ResultJson<AgentEvalGenerateVo> generateCases(String agentId, AgentEvalGenerateRequest body) {
        return safe(() -> agentEvalService.generateFromSessions(agentId, body == null ? null : body.toJson()));
    }

    public ResultJson<AgentEvalRunVo> startRun(String agentId, AgentEvalRunRequest body) {
        return safe(() -> {
            List<String> caseIds = null;
            if (body != null && body.getCaseIds() instanceof List<?> list) {
                caseIds = list.stream().map(String::valueOf).toList();
            }
            String trigger = body == null || body.getTrigger() == null ? null : String.valueOf(body.getTrigger());
            boolean allowSideEffects = body != null
                    && (Boolean.TRUE.equals(body.getAllowSideEffects())
                    || "true".equalsIgnoreCase(String.valueOf(body.getAllowSideEffects())));
            Integer revision = parseInteger(body == null ? null : body.getRevision());
            AgentEvalRun run = agentEvalService.startRun(agentId, trigger, caseIds, allowSideEffects, revision);
            return AgentEvalRunVo.from(run);
        });
    }

    public ResultJson<AgentEvalRunPageVo> runs(String agentId, int page, int size) {
        return safe(() -> agentEvalService.runsOf(agentId, page, size));
    }

    public ResultJson<AgentEvalRunDetailVo> run(String runId) {
        return safe(() -> agentEvalService.runDetail(runId));
    }

    public ResultJson<AgentEvalCancelVo> cancelRun(String runId) {
        return safe(() -> agentEvalService.cancelRun(runId));
    }

    public ResultJson<AgentEvalBaselineVo> setBaseline(String agentId, AgentEvalBaselineRequest body) {
        return safe(() -> {
            String runId = body == null || body.getRunId() == null ? null : String.valueOf(body.getRunId());
            if (runId == null || runId.isBlank()){ throw new BizException("缺少 runId"); }
            return agentEvalService.setBaseline(agentId, runId);
        });
    }

    public ResultJson<AgentEvalCompareVo> compare(String agentId, String runA, String runB) {
        return safe(() -> agentEvalService.compare(agentId, runA, runB));
    }

    public ResultJson<AgentEvalGateVo> gate(String agentId) {
        return safe(() -> agentEvalService.gateStatus(agentId));
    }

    public ResultJson<AgentEvalGateVo> gateCheck(String agentId, AgentEvalGateRequest payload) {
        return safe(() -> agentEvalService.gateCheck(agentId, payload == null ? null : payload.toMap()));
    }

    private static <T> ResultJson<T> safe(Supplier<T> action) {
        try {
            return ResultJson.ok(action.get());
        } catch (BizException e) {
            return ResultJson.error(e.getCode(), e.getMessage());
        }
    }

    private static Integer parseInteger(Object v) {
        if (v == null){ return null; }
        if (v instanceof Number n){ return n.intValue(); }
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
