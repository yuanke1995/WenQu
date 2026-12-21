package com.wenqu.ai.service.eval;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.AgentEvalResultMapper;
import com.wenqu.ai.mapper.AgentEvalRunMapper;
import com.wenqu.ai.model.AgentEvalResult;
import com.wenqu.ai.model.AgentEvalRun;
import com.wenqu.ai.vo.agenteval.AgentEvalBaselineVo;
import com.wenqu.ai.vo.agenteval.AgentEvalCompareCountsVo;
import com.wenqu.ai.vo.agenteval.AgentEvalCompareMetricsVo;
import com.wenqu.ai.vo.agenteval.AgentEvalCompareRowVo;
import com.wenqu.ai.vo.agenteval.AgentEvalCompareVo;
import com.wenqu.ai.vo.agenteval.AgentEvalRunVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 评测运行对比与基线：逐用例对比两次运行、结论推导与基线锚点设置。
 * 从 {@link AgentEvalService} 拆出。
 */
@Component
@RequiredArgsConstructor
class AgentEvalCompareService {

    private final AgentEvalRunMapper runMapper;
    private final AgentEvalResultMapper resultMapper;
    private final AgentEvalAccess access;

    /** 两次运行对比（plan §6.4 口径：两次运行逐用例对比，不比较绝对版本配置） */
    AgentEvalCompareVo compare(String agentId, String runAId, String runBId) {
        access.mustReadable(agentId);
        AgentEvalRun a = runMapper.selectById(runAId);
        AgentEvalRun b = runMapper.selectById(runBId);
        if (a == null || b == null){ throw new BizException(404, "要对比的运行不存在"); }
        if (!agentId.equals(a.getAgentId()) || !agentId.equals(b.getAgentId())) {
            throw new BizException("只能对比同一智能体的两次运行");
        }
        Map<String, AgentEvalResult> ra = resultsByCase(runAId);
        Map<String, AgentEvalResult> rb = resultsByCase(runBId);
        Set<String> caseIds = new LinkedHashSet<>();
        caseIds.addAll(ra.keySet());
        caseIds.addAll(rb.keySet());

        List<AgentEvalCompareRowVo> rows = new ArrayList<>();
        CompareCounts counts = new CompareCounts();
        for (String cid : caseIds) {
            rows.add(rowFor(cid, ra.get(cid), rb.get(cid), counts));
        }
        rows.sort((r1, r2) -> {
            double v1 = r1.delta() == null ? -999 : r1.delta();
            double v2 = r2.delta() == null ? -999 : r2.delta();
            return Double.compare(v1, v2);   // 掉分最多的排最前（最该看的在前）
        });

        Double raRate = a.getPassRate();
        Double rbRate = b.getPassRate();
        String conclusion = conclusionOf(raRate, rbRate);
        // 指标可空（评判不可用的运行没有综合分、失败运行没有耗时）
        AgentEvalCompareMetricsVo metrics = new AgentEvalCompareMetricsVo(
                raRate, rbRate, a.getAvgScore(), b.getAvgScore(),
                a.getAvgLatencyMs(), b.getAvgLatencyMs(), perCaseTokens(a), perCaseTokens(b));
        return new AgentEvalCompareVo(
                AgentEvalRunVo.from(a),
                AgentEvalRunVo.from(b),
                metrics,
                rows,
                new AgentEvalCompareCountsVo(counts.changed, counts.worse, counts.better, counts.onlyBFailed),
                conclusion);
    }

    private AgentEvalCompareRowVo rowFor(String cid, AgentEvalResult x, AgentEvalResult y, CompareCounts counts) {
        Double sa = x == null ? null : x.getScore();
        Double sb = y == null ? null : y.getScore();
        Double delta = (sa == null || sb == null) ? null : round2(sb - sa);
        boolean aPassed = x != null && x.getPassed() != null && x.getPassed() == 1;
        boolean bPassed = y != null && y.getPassed() != null && y.getPassed() == 1;
        String verdict = verdictOf(new VerdictInput(x, y, aPassed, bPassed, delta), counts);
        if (!"flat".equals(verdict) && !"removed".equals(verdict)){ counts.changed++; }
        return new AgentEvalCompareRowVo(
                cid,
                (y != null ? y : x).getQuestion(),
                sa,
                sb,
                delta,
                aPassed,
                bPassed,
                verdict,
                y != null && y.getFailureReason() != null ? y.getFailureReason()
                        : (x != null && x.getFailureReason() != null ? x.getFailureReason() : null));
    }

    private record VerdictInput(AgentEvalResult x, AgentEvalResult y, boolean aPassed, boolean bPassed,
                                Double delta) {
    }

    private static String verdictOf(VerdictInput in, CompareCounts counts) {
        AgentEvalResult x = in.x();
        AgentEvalResult y = in.y();
        boolean aPassed = in.aPassed();
        boolean bPassed = in.bPassed();
        Double delta = in.delta();
        if (x == null) {
            return "new";          // B 新增用例
        } else if (y == null) {
            return "removed";      // B 已删除用例
        } else if (aPassed && !bPassed) {
            counts.onlyBFailed++;
            return "onlyBFailed";
        } else if (delta != null && delta <= -1) {
            counts.worse++;
            return "worse";
        } else if (delta != null && delta >= 1) {
            counts.better++;
            return "better";
        }
        return "flat";
    }

    private static String conclusionOf(Double raRate, Double rbRate) {
        if (raRate == null || rbRate == null){ return "两次运行有未完成的一方，结论不可比"; }
        if (rbRate < raRate - 0.01){ return "本版整体变差，不建议直接发布"; }
        if (rbRate > raRate + 0.01){ return "本版整体变好"; }
        return "整体持平";
    }

    /** 设为基线：把指定成功运行标记为该智能体「较上版」的比较锚点（落在最近一次成功运行上） */
    AgentEvalBaselineVo setBaseline(String agentId, String runId) {
        // 基线是评测数据，不动智能体；与「运行回归」同口径按可读判，否则内置「问渠」跑完也设不了基线
        access.mustReadable(agentId);
        AgentEvalRun target = runMapper.selectById(runId);
        if (target == null || !agentId.equals(target.getAgentId())
                || !"succeeded".equals(target.getStatus())) {
            throw new BizException("基线必须是一次已完成的成功运行");
        }
        AgentEvalRun latest = latestRun(agentId, "succeeded");
        if (latest == null){ throw new BizException("该智能体还没有成功运行，无法设基线"); }
        latest.setBaselineRunId(runId);
        runMapper.updateById(latest);
        return new AgentEvalBaselineVo(runId, latest.getId());
    }

    private AgentEvalRun latestRun(String agentId, String status) {
        return runMapper.selectOne(new LambdaQueryWrapper<AgentEvalRun>()
                .eq(AgentEvalRun::getAgentId, agentId)
                .eq(AgentEvalRun::getStatus, status)
                .orderByDesc(AgentEvalRun::getCreateTime)
                .last("LIMIT 1"));
    }

    private List<AgentEvalResult> resultsOf(String runId) {
        return resultMapper.selectList(new LambdaQueryWrapper<AgentEvalResult>()
                .eq(AgentEvalResult::getRunId, runId));
    }

    private Map<String, AgentEvalResult> resultsByCase(String runId) {
        Map<String, AgentEvalResult> out = new LinkedHashMap<>();
        for (AgentEvalResult r : resultsOf(runId)) {
            if (r.getCaseId() != null){ out.putIfAbsent(r.getCaseId(), r); }
        }
        return out;
    }

    private double perCaseTokens(AgentEvalRun r) {
        if (r.getTotalTokens() == null || r.getTotal() == null || r.getTotal() == 0){ return 0; }
        return round2(r.getTotalTokens() / (double) r.getTotal());
    }

    private static Double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    /** 对比计数累加器 */
    private static final class CompareCounts {
        private int worse;
        private int better;
        private int onlyBFailed;
        private int changed;
    }
}
