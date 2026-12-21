package com.wenqu.ai.service.eval;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.AgentEvalResultMapper;
import com.wenqu.ai.mapper.AgentEvalRunMapper;
import com.wenqu.ai.model.AgentEvalResult;
import com.wenqu.ai.model.AgentEvalRun;
import com.wenqu.ai.model.AgentEvalSuite;
import com.wenqu.ai.vo.agenteval.AgentEvalGateVo;
import com.wenqu.ai.vo.agenteval.AgentEvalRunBriefVo;
import com.wenqu.ai.vo.agenteval.AgentEvalRunningVo;
import com.wenqu.ai.vo.agenteval.AgentEvalSuiteBriefVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;
import com.wenqu.ai.service.agents.AgentService;

/**
 * 评测门禁推导：五态判据（none/unevaluated/changed/running/pass/below）、保存前检查与运行中进度。
 * 从 {@link AgentEvalService} 拆出。
 */
@Component
@RequiredArgsConstructor
class AgentEvalGateService {

    private final AgentEvalRunMapper runMapper;
    private final AgentEvalResultMapper resultMapper;
    private final AgentEvalCaseService caseService;
    private final AgentEvalAccess access;
    private final AgentService agentService;

    /** 门禁状态（列表与详情共用判据，编辑器保存前查询同源） */
    AgentEvalGateVo gateStatus(String agentId) {
        access.mustReadable(agentId);
        return gateOf(agentId);
    }

    /** 保存前检查：门禁状态 + 本次保存的字段级 diff（不落任何数据）。门禁恒为提示档：只弹检查不拦保存。 */
    AgentEvalGateVo gateCheck(String agentId, Map<String, Object> payload) {
        access.mustManageable(agentId);
        AgentEvalGateVo g = gateOf(agentId);
        return new AgentEvalGateVo(g.hasSuite(), g.thresholdRate(), g.agentVersion(), g.gate(),
                g.caseCount(), g.lastRun(), g.runningRun(), g.severe(),
                agentService.diffForGate(agentId, payload));
    }

    /** 门禁推导核心：五态判据（plan §3.2 表） */
    AgentEvalGateVo gateOf(String agentId) {
        AgentEvalSuite suite = caseService.suiteOf(agentId);
        boolean hasSuite = suite != null;
        Double thresholdRate = suite == null ? null : suite.getThresholdRate();
        int version = agentService.currentVersionNumber(agentId);

        AgentEvalRunningVo running = runningRunFor(agentId);
        if (running != null) {
            return new AgentEvalGateVo(hasSuite, thresholdRate, version, "running", null, null,
                    running, null, null);
        }
        if (suite == null) {
            return new AgentEvalGateVo(false, null, version, "none", null, null, null, null, null);
        }
        AgentEvalRun last = latestRun(agentId, "succeeded");
        int caseCount = caseService.casesOf(suite.getId(), 1).size();
        if (last == null) {
            return new AgentEvalGateVo(true, thresholdRate, version, "unevaluated", caseCount, null, null, null, null);
        }
        AgentEvalRunBriefVo lastRun = runBrief(last);
        if (last.getAgentVersion() != null && version > last.getAgentVersion()) {
            return new AgentEvalGateVo(true, thresholdRate, version, "changed", caseCount, lastRun, null, null, null);
        }
        boolean severe = resultMapper.selectCount(new LambdaQueryWrapper<AgentEvalResult>()
                .eq(AgentEvalResult::getRunId, last.getId())
                .eq(AgentEvalResult::getPassed, 0)
                .eq(AgentEvalResult::getScore, 0)) > 0;
        double threshold = suite.getThresholdRate() == null ? 80 : suite.getThresholdRate();
        Double rate = last.getPassRate();
        boolean ok = rate != null && rate >= threshold && !severe;
        return new AgentEvalGateVo(true, thresholdRate, version, ok ? "pass" : "below", caseCount, lastRun,
                null, severe, null);
    }

    /** 运行中的进度视图（无 running 运行返回 null） */
    AgentEvalRunningVo runningRunFor(String agentId) {
        AgentEvalRun running = latestRun(agentId, "running");
        if (running == null){ return null; }
        long done = resultMapper.selectCount(new LambdaQueryWrapper<AgentEvalResult>()
                .eq(AgentEvalResult::getRunId, running.getId()));
        return new AgentEvalRunningVo(running.getId(), done, running.getTotal());
    }

    /** 套件三设置字段的兜底视图（saveSuite 会填默认，防手工改库/老行） */
    AgentEvalSuiteBriefVo suiteBriefOf(String agentId) {
        AgentEvalSuite suite = caseService.suiteOf(agentId);
        if (suite == null){ return null; }
        return new AgentEvalSuiteBriefVo(
                suite.getId(),
                suite.getThresholdRate() == null ? 80.0 : suite.getThresholdRate(),
                suite.getPassScore() == null ? 60.0 : suite.getPassScore(),
                suite.getEnabled() == null ? 1 : suite.getEnabled());
    }

    private AgentEvalRun latestRun(String agentId, String status) {
        return runMapper.selectOne(new LambdaQueryWrapper<AgentEvalRun>()
                .eq(AgentEvalRun::getAgentId, agentId)
                .eq(AgentEvalRun::getStatus, status)
                .orderByDesc(AgentEvalRun::getCreateTime)
                .last("LIMIT 1"));
    }

    private AgentEvalRunBriefVo runBrief(AgentEvalRun r) {
        return new AgentEvalRunBriefVo(
                r.getId(),
                r.getStatus(),
                r.getPassRate(),
                r.getPassed(),
                r.getTotal(),
                r.getAvgScore(),
                r.getAvgLatencyMs(),
                r.getAgentVersion(),
                r.getAgentRevision(),
                r.getOverrideFingerprint(),
                r.getTriggerKind(),
                r.getStartedAt(),
                r.getFinishedAt());
    }
}
