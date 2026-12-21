package com.wenqu.ai.service;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.model.RetrievalEvalResult;
import com.wenqu.ai.model.RetrievalEvalRun;
import com.wenqu.ai.model.RetrievalEvalSet;
import com.wenqu.ai.vo.eval.EvalCaseCountsVo;
import com.wenqu.ai.vo.eval.EvalCaseRowVo;
import com.wenqu.ai.vo.eval.EvalIssueRowVo;
import com.wenqu.ai.vo.eval.EvalOverviewIssuesVo;
import com.wenqu.ai.vo.eval.EvalOverviewVo;
import com.wenqu.ai.vo.eval.EvalResultRowVo;
import com.wenqu.ai.vo.eval.EvalRunEntityVo;
import com.wenqu.ai.vo.eval.EvalRunSummaryVo;
import com.wenqu.ai.vo.eval.EvalScheduleVo;
import com.wenqu.ai.vo.eval.EvalSetDetailVo;
import com.wenqu.ai.vo.eval.EvalSetVo;
import com.wenqu.ai.vo.eval.EvalTrendPointVo;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 检索评估运行侧的视图组装（从 {@code RetrievalEvalRunService} 抽出的纯拼装）。
 *
 * <p>为什么单独一类：JSON 列解析、指标取键、组摘要挑选这些是「界面看什么」的映射，
 * 与运行编排（启动/取消/对比/落库）无关；混在一起时改一个字段要在执行代码里翻找。
 *
 * @author yuanke
 */
public final class EvalRunViews {

    private EvalRunViews() {
    }

    /** 运行摘要（历史行 / 对比两端 / 总览最近一次共用）；baseline 为 null 时不出该键。 */
    public static EvalRunSummaryVo runSummary(RetrievalEvalRun r, Boolean baseline) {
        JSONArray gs = parseArray(r.getGroupsJson());
        return new EvalRunSummaryVo(
                r.getId(),
                r.getSetId(),
                r.getSetVersion(),
                r.getScopeKbId(),
                r.getTriggerKind(),
                r.getStatus(),
                r.getTotal(),
                r.getDone(),
                r.getElapsedMs(),
                r.getWarning(),
                r.getError(),
                r.getStaleExpected(),
                parseArray(r.getTimedOutGroups()),
                r.getJudgeModel(),
                r.getCreateTime(),
                r.getFinishedAt(),
                parseObject(r.getMetricsJson()),
                toGroupList(gs),
                bestGroupName(gs),
                gateOf(r),
                baseline);
    }

    /** 运行详情视图。 */
    public static EvalRunEntityVo entity(RetrievalEvalRun run) {
        return EvalRunEntityVo.from(run);
    }

    /** 逐题结果行。 */
    public static EvalResultRowVo resultRow(RetrievalEvalResult r) {
        return new EvalResultRowVo(
                r.getId(),
                r.getGroupName(),
                r.getGroupMode(),
                r.getCaseId(),
                r.getQuestion(),
                r.getAnswerability(),
                r.getExpectedAction(),
                parseArray(r.getExpectedIds()),
                parseArray(r.getHitsJson()),
                parseObject(r.getRecallJson()),
                r.getMrr(),
                r.getFirstRank(),
                r.getExpectedCount(),
                r.getHitCount(),
                r.getJudgeCovered(),
                r.getJudgeNote(),
                r.getError(),
                r.getLatencyMs());
    }

    /** 总览待处理题（落空/低相关）。 */
    public static EvalIssueRowVo issueRow(RetrievalEvalResult r) {
        return new EvalIssueRowVo(r.getCaseId(), r.getQuestion(), recall5(r), r.getFirstRank(),
                r.getExpectedCount());
    }

    /** 总览趋势点（按运行时间正序由调用方保证）。 */
    public static EvalTrendPointVo trendPoint(RetrievalEvalRun r) {
        Map<String, Object> m = parseObject(r.getMetricsJson());
        return new EvalTrendPointVo(r.getId(), r.getCreateTime(), r.getStatus(), r.getTriggerKind(),
                m.get("recall@5"), m.get("MRR"), m.get("hitRate"), m.get("nDCG@10"));
    }

    /** 总览视图。 */
    public static EvalOverviewVo overview(EvalSetVo set, EvalSetDetailVo detail, String judgeModel,
                                   Map<String, Object> lastAutoReport, String configFingerprint,
                                   boolean paramsStale, EvalScheduleVo schedule,
                                   EvalRunSummaryVo lastRun, EvalRunSummaryVo baselineRun,
                                   List<EvalTrendPointVo> trend, EvalOverviewIssuesVo issues,
                                   Map<String, Object> lastRunMetrics, Map<String, Object> gate,
                                   Map<String, Object> runningRun) {
        return new EvalOverviewVo.Full(
                set,
                detail.caseCount(),
                detail.verifiedCount(),
                detail.confirmedCount(),
                detail.runnableCount(),
                detail.evaluableCount(),
                detail.weakCount(),
                detail.withExpectedCount(),
                detail.staleExpected(),
                detail.qualityScore(),
                judgeModel,
                lastAutoReport,
                configFingerprint,
                paramsStale,
                schedule,
                lastRun,
                baselineRun,
                trend,
                issues,
                lastRunMetrics,
                gate,
                runningRun);
    }

    /** 无评估集时的总览（原实现提前返回，不含 gate/lastRunMetrics/runningRun）。 */
    public static EvalOverviewVo emptyOverview(EvalSetDetailVo detail, String judgeModel,
                                               Map<String, Object> lastAutoReport, String configFingerprint,
                                               boolean paramsStale, EvalScheduleVo schedule) {
        return new EvalOverviewVo.Empty(null, detail.caseCount(), null, null, null, null, null, null, null,
                detail.qualityScore(), judgeModel, lastAutoReport, configFingerprint, paramsStale, schedule,
                null, null, List.of(), new EvalOverviewIssuesVo(List.of(), List.of(), List.of(), 0));
    }

    /** 总览待处理分类（各取前 10 条）。 */
    public static EvalOverviewIssuesVo issues(List<EvalIssueRowVo> miss, List<EvalIssueRowVo> low,
                                       List<EvalCaseRowVo> stale, int unverifiedCount) {
        return new EvalOverviewIssuesVo(
                miss.stream().limit(10).toList(),
                low.stream().limit(10).toList(),
                stale.stream().limit(10).toList(),
                unverifiedCount);
    }

    /** 用例分类计数（列表页签角标）。 */
    public static EvalCaseCountsVo counts(List<EvalCaseRowVo> rows) {
        return new EvalCaseCountsVo(
                rows.size(),
                (int) rows.stream().filter(r -> Integer.valueOf(1).equals(r.needsReview())).count(),
                (int) rows.stream().filter(r -> Integer.valueOf(1).equals(r.enabled())
                        && Integer.valueOf(0).equals(r.needsReview())
                        && "answerable_in_scope".equals(r.answerability())).count(),
                (int) rows.stream().filter(r -> Integer.valueOf(1).equals(r.enabled())
                        && Integer.valueOf(0).equals(r.needsReview())).count(),
                (int) rows.stream().filter(r -> "answerable_in_scope".equals(r.answerability())).count(),
                (int) rows.stream().filter(r -> "unanswerable_in_scope".equals(r.answerability())).count(),
                (int) rows.stream().filter(r -> "out_of_scope".equals(r.answerability())).count(),
                (int) rows.stream().filter(r -> "permission_denied".equals(r.answerability())).count(),
                (int) rows.stream().filter(r -> "false_premise".equals(r.answerability())).count(),
                (int) rows.stream().filter(r -> r.lastRecall5() != null && r.lastRecall5() == 0).count(),
                (int) rows.stream().filter(r -> r.lastRecall5() != null
                        && r.lastRecall5() > 0 && r.lastRecall5() < 0.5).count(),
                (int) rows.stream().filter(r -> "stale".equals(r.quality())).count(),
                (int) rows.stream().filter(r -> "unverified".equals(r.quality())).count(),
                (int) rows.stream().filter(r -> "verified".equals(r.quality())).count(),
                (int) rows.stream().filter(r -> Integer.valueOf(0).equals(r.enabled())).count(),
                (int) rows.stream().filter(r -> r.tags() != null
                        && r.tags().contains("regression")).count());
    }

    /** 门禁 JSON → Map（无则 null）。 */
    public static Map<String, Object> gateOf(RetrievalEvalRun run) {
        if (run == null || run.getGateJson() == null || run.getGateJson().isBlank()){ return null; }
        try {
            return JSON.parseObject(run.getGateJson());
        } catch (Exception e) {
            return null;
        }
    }

    /** 最佳参数组名（按 recall@5 取最大）。 */
    public static String bestGroupName(JSONArray groups) {
        if (groups == null || groups.isEmpty()){ return null; }
        String best = null;
        double bestScore = -1;
        for (int i = 0; i < groups.size(); i++) {
            JSONObject g = groups.getJSONObject(i);
            JSONObject m = g.getJSONObject("metrics");
            if (m == null){ continue; }
            double score = m.getDoubleValue("recall@5");
            if (score > bestScore) {
                bestScore = score;
                best = g.getString("name");
            }
        }
        return best;
    }

    /** JSON 组摘要数组 → Map 列表（VO 字段类型固定，不改对外形状）。 */
    public static List<Map<String, Object>> toGroupList(JSONArray arr) {
        if (arr == null){ return List.of(); }
        List<Map<String, Object>> out = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            JSONObject o = arr.getJSONObject(i);
            if (o != null){ out.add(o); }
        }
        return out;
    }

    public static List<Map<String, Object>> toGroupList(String json) {
        return toGroupList(parseArray(json));
    }

    /** 解析 JSON 数组（坏数据返回 null）。 */
    public static JSONArray parseArray(String json) {
        if (json == null || json.isBlank()){ return null; }
        try {
            return JSON.parseArray(json);
        } catch (Exception e) {
            return null;
        }
    }

    /** 解析 JSON 对象（空/坏数据返回空对象）。 */
    public static JSONObject parseObject(String json) {
        JSONObject o = parseObjectOrNull(json);
        return o == null ? new JSONObject() : o;
    }

    public static JSONObject parseObjectOrNull(String json) {
        if (json == null || json.isBlank()){ return null; }
        try {
            return JSON.parseObject(json);
        } catch (Exception e) {
            return null;
        }
    }

    /** 首个参数组名。 */
    public static String firstGroupName(RetrievalEvalRun run) {
        JSONArray groups = parseArray(run.getGroupsJson());
        if (groups == null || groups.isEmpty()){ return null; }
        return groups.getJSONObject(0).getString("name");
    }

    /** 单题 recall@5（缺 recall 列按 0）。 */
    public static double recall5(RetrievalEvalResult r) {
        if (r == null){ return 0; }
        JSONObject o = parseObjectOrNull(r.getRecallJson());
        return o == null ? 0 : o.getDoubleValue("recall@5");
    }

    /** 评估集 → VO（null 安全）。 */
    public static EvalSetVo set(RetrievalEvalSet set) {
        return EvalSetVo.from(set);
    }
}
