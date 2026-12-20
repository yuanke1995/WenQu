package com.wenqu.ai.service.agentevalapi;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.AgentEvalBaselineRequest;
import com.wenqu.ai.dto.AgentEvalCasesRequest;
import com.wenqu.ai.dto.AgentEvalGateRequest;
import com.wenqu.ai.dto.AgentEvalGenerateRequest;
import com.wenqu.ai.dto.AgentEvalRunRequest;
import com.wenqu.ai.dto.AgentEvalSuiteRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.AgentEvalService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.function.Supplier;

/** 智能体评测与发布门禁接口编排：DTO 解包与 BizException 统一包络。 */
@Service
@RequiredArgsConstructor
public class AgentEvalWebService {

    private final AgentEvalService agentEvalService;

    public ResultJson summary() {
        return ResultJson.ok(agentEvalService.summary());
    }

    public ResultJson suite(String agentId) {
        return safe(() -> agentEvalService.suiteDetail(agentId));
    }

    public ResultJson saveSuite(String agentId, AgentEvalSuiteRequest body) {
        return safe(() -> agentEvalService.saveSuite(agentId, body == null ? null : body.toMap()));
    }

    public ResultJson mutateCases(String agentId, AgentEvalCasesRequest body) {
        return safe(() -> agentEvalService.mutateCases(agentId, body == null ? null : body.toJson()));
    }

    public ResultJson generateCases(String agentId, AgentEvalGenerateRequest body) {
        return safe(() -> agentEvalService.generateFromSessions(agentId, body == null ? null : body.toJson()));
    }

    public ResultJson startRun(String agentId, AgentEvalRunRequest body) {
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
            return agentEvalService.startRun(agentId, trigger, caseIds, allowSideEffects, revision);
        });
    }

    public ResultJson runs(String agentId, int page, int size) {
        return safe(() -> agentEvalService.runsOf(agentId, page, size));
    }

    public ResultJson run(String runId) {
        return safe(() -> agentEvalService.runDetail(runId));
    }

    public ResultJson cancelRun(String runId) {
        return safe(() -> agentEvalService.cancelRun(runId));
    }

    public ResultJson setBaseline(String agentId, AgentEvalBaselineRequest body) {
        return safe(() -> {
            String runId = body == null || body.getRunId() == null ? null : String.valueOf(body.getRunId());
            if (runId == null || runId.isBlank()) throw new BizException("缺少 runId");
            return agentEvalService.setBaseline(agentId, runId);
        });
    }

    public ResultJson compare(String agentId, String runA, String runB) {
        return safe(() -> agentEvalService.compare(agentId, runA, runB));
    }

    public ResultJson gate(String agentId) {
        return safe(() -> agentEvalService.gateStatus(agentId));
    }

    public ResultJson gateCheck(String agentId, AgentEvalGateRequest payload) {
        return safe(() -> agentEvalService.gateCheck(agentId, payload == null ? null : payload.toMap()));
    }

    private static ResultJson safe(Supplier<Object> action) {
        try {
            return ResultJson.ok(action.get());
        } catch (BizException e) {
            return ResultJson.error(e.getCode(), e.getMessage());
        }
    }

    private static Integer parseInteger(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.intValue();
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
