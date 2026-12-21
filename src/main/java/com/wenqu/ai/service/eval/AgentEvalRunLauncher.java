package com.wenqu.ai.service.eval;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.agent.chat.AgentTurnOverride;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.mapper.AgentEvalRunMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.AgentEvalCase;
import com.wenqu.ai.model.AgentEvalRun;
import com.wenqu.ai.model.AgentEvalSuite;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import com.wenqu.ai.service.agents.AgentService;

/**
 * 评测运行启动：闸门校验（套件/用例数/每智能体 1 个/全局并发）、用例解析、运行行落库并提交跑批。
 * 从 {@link AgentEvalService} 拆出。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class AgentEvalRunLauncher {

    private final AgentEvalRunMapper runMapper;
    private final AgentEvalCaseService caseService;
    private final AgentEvalAccess access;
    private final AgentService agentService;
    private final AgentEvalRunner runner;
    private final AgentEvalScorer scorer;

    /**
     * 启动回归；{@code revision} 非空时按该历史版本快照执行（不修改线上智能体）。
     * <p>评测的历史重测/对比必须走 revision，不得回滚线上配置——回滚会改变其它会话下一轮看到的智能体。
     */
    AgentEvalRun startRun(String agentId, String trigger, List<String> caseIds,
                          boolean allowSideEffects, Integer revision) {
        if (allowSideEffects) {
            // 安全边界（plan §10）：默认只读评测；「允许副作用工具」需要显式开关——当前仅支持只读，
            // 打开即拒，宁可报错也不静默放宽。
            throw new BizException("评测默认只读，暂不支持放开有副作用的工具");
        }
        // 评测只读且不改智能体：能读就能跑。内置「问渠」created_by=system，非管理员的
        // manageable 恒为 false，按管理权判会把它的回归永远挡在门外（线上实测 403）。
        Agent agent = access.mustReadable(agentId);
        AgentEvalSuite suite = caseService.mustSuite(agentId);
        AgentTurnOverride override = revision == null ? null : AgentTurnOverride.revision(revision);
        if (override != null) {
            // 提前 fail-loud：版本不存在/不可读不要等到几十条用例都跑完才发现
            agentService.resolveForTurn(agentId, override);
        }

        List<AgentEvalCase> cases = resolveCases(suite, caseIds);
        if (cases.isEmpty()){ throw new BizException("评测集没有可运行的用例，先添加、采纳或启用用例"); }
        validateCaseLimit(cases);
        checkConcurrency(agentId);
        return insertAndSubmit(new SubmitInput(agentId, trigger, revision, agent, suite, override, cases));
    }

    private List<AgentEvalCase> resolveCases(AgentEvalSuite suite, List<String> caseIds) {
        if (caseIds != null && !caseIds.isEmpty()) {
            List<AgentEvalCase> cases = new ArrayList<>();
            for (String id : caseIds) {
                AgentEvalCase c = caseMapperSelect(id, suite);
                if (c != null){ cases.add(c); }
            }
            return cases;
        }
        return caseService.casesOf(suite.getId(), 1);
    }

    private AgentEvalCase caseMapperSelect(String id, AgentEvalSuite suite) {
        AgentEvalCase c = caseService.caseById(id);
        if (c != null && suite.getId().equals(c.getSuiteId())
                && (c.getEnabled() == null || c.getEnabled() == 1)
                && "approved".equals(c.getReviewStatus())) {
            return c;
        }
        return null;
    }

    private void validateCaseLimit(List<AgentEvalCase> cases) {
        int maxCases = ConfigDefaults.AGENT_EVAL_MAX_CASES;
        if (cases.size() > maxCases) {
            throw new BizException("单次最多跑 " + maxCases + " 条（当前勾选 " + cases.size() + " 条），请减少勾选");
        }
    }

    private void checkConcurrency(String agentId) {
        Long runningOfAgent = runMapper.selectCount(new LambdaQueryWrapper<AgentEvalRun>()
                .eq(AgentEvalRun::getAgentId, agentId).eq(AgentEvalRun::getStatus, "running"));
        if (runningOfAgent != null && runningOfAgent > 0) {
            throw new BizException("该智能体已有评测在跑，等它结束或取消后再试");
        }
        int concurrency = Math.max(1, ConfigDefaults.AGENT_EVAL_CONCURRENCY);
        Long runningGlobal = runMapper.selectCount(new LambdaQueryWrapper<AgentEvalRun>()
                .eq(AgentEvalRun::getStatus, "running"));
        if (runningGlobal != null && runningGlobal >= concurrency) {
            throw new BizException("评测并发已满（" + concurrency + " 个在跑），稍后再试");
        }
    }

    private record SubmitInput(String agentId, String trigger, Integer revision, Agent agent,
                               AgentEvalSuite suite, AgentTurnOverride override, List<AgentEvalCase> cases) {
    }

    private AgentEvalRun insertAndSubmit(SubmitInput in) {
        String agentId = in.agentId();
        String trigger = in.trigger();
        Integer revision = in.revision();
        Agent agent = in.agent();
        AgentEvalSuite suite = in.suite();
        AgentTurnOverride override = in.override();
        List<AgentEvalCase> cases = in.cases();
        AgentEvalRun run = new AgentEvalRun();
        run.setSuiteId(suite.getId());
        run.setAgentId(agentId);
        run.setAgentVersion(agentService.currentVersionNumber(agentId));
        run.setAgentRevision(revision != null ? revision : agentService.currentRevision(agentId));
        run.setOverrideFingerprint(override == null ? null : override.fingerprint());
        run.setTriggerKind(trigger == null || trigger.isBlank() ? "manual" : trigger);
        run.setStatus("running");
        run.setTotal(cases.size());
        run.setJudgeModel(scorer.judgeModel());
        run.setThresholdRate(suite.getThresholdRate());
        run.setPassScore(suite.getPassScore());
        run.setStartedAt(LocalDateTime.now());
        run.setCreatedBy(RequestUser.uid());
        runMapper.insert(run);
        runner.submit(run, suite, agent.getName(), cases);
        log.info("[AGENT-EVAL] 运行已启动 run={} agent={} {} 条（judge={}）",
                run.getId(), agent.getName(), cases.size(), run.getJudgeModel() == null ? "未配置" : run.getJudgeModel());
        return run;
    }
}
