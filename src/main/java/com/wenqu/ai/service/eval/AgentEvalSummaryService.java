package com.wenqu.ai.service.eval;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.AgentEvalRunMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.AgentEvalRun;
import com.wenqu.ai.vo.agenteval.AgentEvalGateVo;
import com.wenqu.ai.vo.agenteval.AgentEvalRecentRunVo;
import com.wenqu.ai.vo.agenteval.AgentEvalRunBriefVo;
import com.wenqu.ai.vo.agenteval.AgentEvalRunningVo;
import com.wenqu.ai.vo.agenteval.AgentEvalSuiteBriefVo;
import com.wenqu.ai.vo.agenteval.AgentEvalSummaryRowVo;
import com.wenqu.ai.vo.agenteval.AgentEvalSummaryVo;
import com.wenqu.ai.vo.agenteval.AgentEvalTodoVo;
import com.wenqu.ai.vo.agenteval.AgentEvalTrendPointVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.wenqu.ai.service.agents.AgentService;

/**
 * 评测总览：可见智能体逐行门禁状态 + 汇总统计 + 近 6 周趋势 + 最近回归。
 * 从 {@link AgentEvalService} 拆出。
 */
@Component
@RequiredArgsConstructor
class AgentEvalSummaryService {

    private final AgentEvalRunMapper runMapper;
    private final AgentService agentService;
    private final AgentEvalGateService gateService;

    /** 评测总览：可见智能体逐行门禁状态 + 汇总统计 + 近 6 周趋势 + 最近回归 */
    AgentEvalSummaryVo summary() {
        List<Agent> agents = agentService.list().stream().filter(agentService::readable).toList();
        LocalDateTime weekStart = LocalDateTime.now().minus(Duration.ofDays(7));
        LocalDateTime sixWeeksAgo = LocalDateTime.now().minus(Duration.ofDays(42));

        List<AgentEvalSummaryRowVo> rows = new ArrayList<>();
        Map<String, Integer> dist = new LinkedHashMap<>();
        for (String k : new String[]{"pass", "changed", "below", "none", "unevaluated", "running"}){ dist.put(k, 0); }
        SummaryAcc acc = new SummaryAcc();
        for (Agent a : agents) {
            rows.add(buildRow(a, dist, acc));
        }

        // 本周回归 + 近 6 周趋势（周桶内成功运行的通过率均值）
        List<AgentEvalRun> recentAll = List.of();
        if (!agents.isEmpty()) {
            recentAll = runMapper.selectList(new LambdaQueryWrapper<AgentEvalRun>()
                    .in(AgentEvalRun::getAgentId, agents.stream().map(Agent::getId).toList())
                    .ge(AgentEvalRun::getCreateTime, sixWeeksAgo)
                    .orderByDesc(AgentEvalRun::getCreateTime)
                    .last("LIMIT 500"));
        }
        long weekRuns = recentAll.stream().filter(r -> r.getCreateTime() != null
                && r.getCreateTime().isAfter(weekStart)).count();
        List<AgentEvalTrendPointVo> trend = weeklyTrend(recentAll, 6);
        List<AgentEvalRecentRunVo> recent = new ArrayList<>();
        for (AgentEvalRun r : recentAll) {
            if (recent.size() >= 3){ break; }
            recent.add(recentRunBrief(r, agentNameOf(agents, r.getAgentId())));
        }

        return new AgentEvalSummaryVo(
                rows,
                dist,
                rows.size() - dist.get("none"),
                rows.size(),
                acc.belowCount,
                acc.rateCount == 0 ? null : round2(acc.rateSum / acc.rateCount),
                acc.rateCount == 0 || acc.prevRateCount == 0 ? null
                        : round2(acc.rateSum / acc.rateCount - acc.prevRateSum / acc.prevRateCount),
                weekRuns,
                trend,
                recent,
                acc.todos.size() > 5 ? acc.todos.subList(0, 5) : acc.todos);
    }

    private AgentEvalSummaryRowVo buildRow(Agent a, Map<String, Integer> dist, SummaryAcc acc) {
        int agentVersion = agentService.currentVersionNumber(a.getId());
        AgentEvalGateVo gate = gateService.gateOf(a.getId());
        String status = gate.gate();
        dist.merge(status, 1, Integer::sum);
        AgentEvalSuiteBriefVo suiteBrief = gateService.suiteBriefOf(a.getId());
        AgentEvalRun last = latestRun(a.getId(), "succeeded");
        AgentEvalRunBriefVo lastRun = last == null ? null : runBrief(last);
        double thresholdRate = suiteBrief == null ? 80 : suiteBrief.thresholdRate();
        Double deltaRate = recordLastRun(a, last, status, thresholdRate, acc);
        AgentEvalRunningVo runningRun = gateService.runningRunFor(a.getId());
        if ("none".equals(status)) {
            acc.todos.add(new AgentEvalTodoVo(a.getId(), a.getName(), "none", "尚未建立评测集"));
        } else if ("changed".equals(status)) {
            acc.todos.add(new AgentEvalTodoVo(a.getId(), a.getName(), "changed", "有变更未评测 · v" + agentVersion));
        }
        return new AgentEvalSummaryRowVo(
                a.getId(),
                a.getName(),
                a.getIcon(),
                a.getIsBuiltin(),
                agentVersion,
                gate,
                suiteBrief,
                gate.caseCount(),
                lastRun,
                deltaRate,
                runningRun);
    }

    private Double recordLastRun(Agent a, AgentEvalRun last, String status, double thresholdRate, SummaryAcc acc) {
        if (last == null){ return null; }
        if (last.getPassRate() != null) {
            acc.rateSum += last.getPassRate();
            acc.rateCount++;
        }
        Double deltaRate = null;
        AgentEvalRun prev = previousSucceeded(a.getId(), last);
        if (prev != null && prev.getPassRate() != null && last.getPassRate() != null) {
            deltaRate = round2(last.getPassRate() - prev.getPassRate());
            acc.prevRateSum += prev.getPassRate();
            acc.prevRateCount++;
        }
        if ("below".equals(status)) {
            acc.belowCount++;
            acc.todos.add(new AgentEvalTodoVo(a.getId(), a.getName(), "below",
                    "低于门槛 · " + AgentEvalScorer.trimNum(last.getPassRate() == null ? 0 : last.getPassRate())
                            + "% / " + AgentEvalScorer.trimNum(thresholdRate) + "%"));
        }
        return deltaRate;
    }

    private AgentEvalRun latestRun(String agentId, String status) {
        return runMapper.selectOne(new LambdaQueryWrapper<AgentEvalRun>()
                .eq(AgentEvalRun::getAgentId, agentId)
                .eq(AgentEvalRun::getStatus, status)
                .orderByDesc(AgentEvalRun::getCreateTime)
                .last("LIMIT 1"));
    }

    private AgentEvalRun previousSucceeded(String agentId, AgentEvalRun after) {
        return runMapper.selectOne(new LambdaQueryWrapper<AgentEvalRun>()
                .eq(AgentEvalRun::getAgentId, agentId)
                .eq(AgentEvalRun::getStatus, "succeeded")
                .ne(AgentEvalRun::getId, after.getId())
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

    private AgentEvalRecentRunVo recentRunBrief(AgentEvalRun r, String agentName) {
        return new AgentEvalRecentRunVo(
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
                r.getFinishedAt(),
                agentName);
    }

    private List<AgentEvalTrendPointVo> weeklyTrend(List<AgentEvalRun> runs, int weeks) {
        List<AgentEvalTrendPointVo> out = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();
        for (int i = weeks - 1; i >= 0; i--) {
            LocalDateTime end = now.minus(Duration.ofDays(7L * i));
            LocalDateTime start = end.minus(Duration.ofDays(7));
            double sum = 0;
            int n = 0;
            for (AgentEvalRun r : runs) {
                if (r.getCreateTime() == null || r.getPassRate() == null){ continue; }
                if (!r.getCreateTime().isBefore(start) && r.getCreateTime().isBefore(end)) {
                    sum += r.getPassRate();
                    n++;
                }
            }
            out.add(new AgentEvalTrendPointVo(
                    (i == 0) ? "本周" : (i == 1 ? "上周" : i + " 周前"),
                    n == 0 ? null : round2(sum / n)));
        }
        return out;
    }

    private String agentNameOf(List<Agent> agents, String agentId) {
        for (Agent a : agents) {
            if (a.getId().equals(agentId)){
                return a.getName();
            }
        }
        return agentId;
    }

    private static Double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    /** 总览逐智能体累加器 */
    private static final class SummaryAcc {
        private int belowCount;
        private double rateSum;
        private int rateCount;
        private double prevRateSum;
        private int prevRateCount;
        private final List<AgentEvalTodoVo> todos = new ArrayList<>();
    }
}
