package com.wenqu.ai.service;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.RetrievalEvalResultMapper;
import com.wenqu.ai.mapper.RetrievalEvalRunMapper;
import com.wenqu.ai.mapper.RetrievalEvalSetMapper;
import com.wenqu.ai.model.RetrievalEvalCase;
import com.wenqu.ai.model.RetrievalEvalResult;
import com.wenqu.ai.model.RetrievalEvalRun;
import com.wenqu.ai.model.RetrievalEvalSet;
import com.wenqu.ai.vo.eval.EvalOverviewCtx;
import com.wenqu.ai.vo.eval.EvalBaselineVo;
import com.wenqu.ai.vo.eval.EvalCancelVo;
import com.wenqu.ai.vo.eval.EvalCaseCountsVo;
import com.wenqu.ai.vo.eval.EvalCasePageVo;
import com.wenqu.ai.vo.eval.EvalCaseRowVo;
import com.wenqu.ai.vo.eval.EvalCompareCountsVo;
import com.wenqu.ai.vo.eval.EvalCompareRowVo;
import com.wenqu.ai.vo.eval.EvalCompareVo;
import com.wenqu.ai.vo.eval.EvalExportRunVo;
import com.wenqu.ai.vo.eval.EvalIssueRowVo;
import com.wenqu.ai.vo.eval.EvalOverviewVo;
import com.wenqu.ai.vo.eval.EvalResultsPageVo;
import com.wenqu.ai.vo.eval.EvalRunDetailVo;
import com.wenqu.ai.vo.eval.EvalRunEntityVo;
import com.wenqu.ai.vo.eval.EvalRunPageVo;
import com.wenqu.ai.vo.eval.EvalRunStartVo;
import com.wenqu.ai.vo.eval.EvalRunSummaryVo;
import com.wenqu.ai.vo.eval.EvalScheduleVo;
import com.wenqu.ai.vo.eval.EvalSetDetailVo;
import com.wenqu.ai.vo.eval.EvalTrendPointVo;
import com.wenqu.ai.util.RequestUser;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 检索评估运行编排：异步实验、历史、基线、跨次对比、灰度应用与总览聚合。
 * <p>计算仍由 {@link RetrievalEvaluationService} 负责；本类只解决「留得住、比得了、能处置」。
 */
@Slf4j
@Service
public class RetrievalEvalRunService {

    private final RetrievalEvalRunMapper runMapper;
    private final RetrievalEvalResultMapper resultMapper;
    private final RetrievalEvalSetMapper setMapper;
    private final RetrievalEvalCatalogService catalog;
    private final RetrievalEvaluationService evaluationService;
    private final RetrievalEvalRunner runner;
    private final ConfigService configService;

    public RetrievalEvalRunService(RetrievalEvalRunMapper runMapper,
                                   RetrievalEvalResultMapper resultMapper,
                                   RetrievalEvalSetMapper setMapper,
                                   RetrievalEvalCatalogService catalog,
                                   RetrievalEvaluationService evaluationService,
                                   RetrievalEvalRunner runner,
                                   ConfigService configService) {
        this.runMapper = runMapper;
        this.resultMapper = resultMapper;
        this.setMapper = setMapper;
        this.catalog = catalog;
        this.evaluationService = evaluationService;
        this.runner = runner;
        this.configService = configService;
    }

    // ==================== 启动运行 ====================

    public EvalRunStartVo startRun(JSONObject body) {
        RetrievalEvalSet set = catalog.requireSet(body == null ? null : body.getString("setId"));
        String scopeFromBody = trimmed(body == null ? null : body.getString("scopeKbId"));
        String scopeFromSet = trimmedOrNull(set.getScopeKbId());
        if (scopeFromBody != null && !scopeFromBody.equals(scopeFromSet)) {
            throw new BizException("运行范围与评估集范围不一致：评估集为 "
                    + (scopeFromSet == null ? "全库" : scopeFromSet) + "，运行指定为 " + scopeFromBody);
        }
        List<RetrievalEvalCase> all = catalog.casesOf(set.getId(), 1);
        if (all.isEmpty()){ throw new BizException("评估集为空或没有启用用例，请先生成/启用评估集"); }
        List<RetrievalEvalCase> cases = selectCases(body, all);
        long evaluableCount = validateCases(cases);
        List<RetrievalEvaluationService.EvalParams> groups = resolveGroups(body);
        List<Integer> ks = parseKs(body);
        boolean includeJudge = body != null && Boolean.TRUE.equals(body.getBoolean("includeJudge"));

        RetrievalEvalRun run = buildManualRun(set, scopeFromSet, evaluableCount, groups, ks, includeJudge);
        runMapper.insert(run);
        runner.submit(run, cases, groups, ks, includeJudge);
        log.info("[Eval] 异步运行启动 {}：{} 组 × {} 条（跳过 {} 条待确认/停用用例）",
                run.getId(), groups.size(), evaluableCount, cases.size() - evaluableCount);
        return new EvalRunStartVo(run.getId(), evaluableCount, cases.size() - (int) evaluableCount,
                groups.size(), run.getTotal(), includeJudge, scopeFromSet);
    }

    private static String trimmedOrNull(String raw) {
        return raw == null || raw.isBlank() ? null : raw.trim();
    }

    private static String trimmed(String raw) {
        return raw == null ? null : raw.trim();
    }

    private static List<RetrievalEvalCase> selectCases(JSONObject body, List<RetrievalEvalCase> all) {
        List<String> caseIds = body == null || body.getJSONArray("caseIds") == null ? null
                : body.getJSONArray("caseIds").toJavaList(String.class);
        return caseIds == null || caseIds.isEmpty() ? all
                : all.stream().filter(c -> caseIds.contains(c.getId())).toList();
    }

    private static long validateCases(List<RetrievalEvalCase> cases) {
        if (cases.isEmpty()){ throw new BizException("所选用例不存在或已停用"); }
        if (cases.size() > 500){ throw new BizException("单次运行用例上限 500 条，请缩小范围"); }
        long evaluableCount = cases.stream().filter(RetrievalEvalCasePolicy::isEvaluable).count();
        if (evaluableCount == 0) {
            throw new BizException("所选 " + cases.size()
                    + " 条用例中没有可执行项：需先人工确认标签（待复核/停用不参与运行）");
        }
        return evaluableCount;
    }

    private List<RetrievalEvaluationService.EvalParams> resolveGroups(JSONObject body) {
        List<RetrievalEvaluationService.EvalParams> groups = parseGroups(body);
        if (groups.isEmpty()) {
            groups = List.of(new RetrievalEvaluationService.EvalParams(
                    "当前配置", "normal", null, null, null, null, null, null, null, null));
        }
        if (groups.size() > 8){ throw new BizException("参数组最多 8 组"); }
        return groups;
    }

    private RetrievalEvalRun buildManualRun(RetrievalEvalSet set, String scopeFromSet, long evaluableCount,
                                            List<RetrievalEvaluationService.EvalParams> groups,
                                            List<Integer> ks, boolean includeJudge) {
        RetrievalEvalRun run = new RetrievalEvalRun();
        run.setSetId(set.getId());
        run.setSetVersion(set.getVersion());
        run.setScopeKbId(scopeFromSet);
        run.setTriggerKind("manual");
        run.setStatus("running");
        run.setTotal(Math.toIntExact(evaluableCount) * groups.size());
        run.setDone(0);
        run.setKList(JSON.toJSONString(ks));
        run.setParamsId(fingerprint(groups));
        run.setGroupsJson(JSON.toJSONString(groups.stream().map(this::paramMap).toList()));
        run.setStaleExpected(0);
        run.setBaselineRunId(set.getBaselineRunId());
        run.setJudgeModel(includeJudge ? configService.get("eval.judgeModel") : null);
        run.setStartedAt(LocalDateTime.now());
        run.setCreatedBy(RequestUser.uid());
        return run;
    }

    /** 定时体检：复用既有护栏与报告，落一条运行历史供趋势查看。 */
    public Map<String, Object> runScheduledCheck() {
        RetrievalEvalSet active = catalog.activeSet(null);
        String fingerprint = runner.configFingerprint(active == null ? null : active.getScopeKbId());
        RetrievalEvaluationService.AutoCheckOutcome checked = evaluationService.runAutoCheck(fingerprint);
        Map<String, Object> report = checked.report();
        boolean notified = false;
        try {
            notified = recordScheduledRun(active, checked, report);
        } catch (Exception e) {
            log.warn("[Eval] 定时体检历史落库失败（不影响报告）: {}", e.getMessage());
        }
        if (!notified && "decline".equals(report.get("status"))) {
            runner.notifyDecline(active, null, report);
        }
        return report;
    }

    private boolean recordScheduledRun(RetrievalEvalSet active,
                                       RetrievalEvaluationService.AutoCheckOutcome checked,
                                       Map<String, Object> report) {
        if (active == null || report == null) {
            return false;
        }
        Object rawMetrics = report.get("metrics");
        if (!(rawMetrics instanceof Map<?, ?> metrics) || metrics.isEmpty()) {
            return false;
        }
        RetrievalEvalSet set = active;
        RetrievalEvalRun run = buildScheduledRun(set, report, metrics);
        runMapper.insert(run);
        runner.persistAutoResults(run, catalog.casesOf(set.getId(), null), checked.group());
        if (set.getBaselineRunId() == null) {
            set.setBaselineRunId(run.getId());
            setMapper.updateById(set);
        }
        runner.evaluateGate(run);
        report.put("runId", run.getId());
        evaluationService.stampLastReportRunId(run.getId());
        if ("decline".equals(report.get("status"))) {
            runner.notifyDecline(set, run, report);
            return true;
        }
        return false;
    }

    private static RetrievalEvalRun buildScheduledRun(RetrievalEvalSet set, Map<String, Object> report,
                                                      Map<?, ?> metrics) {
        RetrievalEvalRun run = new RetrievalEvalRun();
        run.setSetId(set.getId());
        run.setSetVersion(set.getVersion());
        run.setScopeKbId(set.getScopeKbId());
        run.setTriggerKind("scheduled");
        run.setStatus("decline".equals(report.get("status")) ? "partial" : "succeeded");
        int caseCount = intOf(report.get("caseCount"), 0);
        run.setTotal(caseCount);
        run.setDone(caseCount);
        run.setKList(JSON.toJSONString(List.of(5, 10)));
        Map<String, Object> groupSummary = new LinkedHashMap<>();
        groupSummary.put("name", "当前配置");
        groupSummary.put("mode", "normal");
        groupSummary.put("metrics", metrics);
        groupSummary.put("caseCount", caseCount);
        groupSummary.put("layers", report.get("layers"));
        groupSummary.put("judgeScore", report.get("judgeScore"));
        run.setGroupsJson(JSON.toJSONString(List.of(groupSummary)));
        run.setMetricsJson(JSON.toJSONString(metrics));
        run.setStaleExpected(intOf(report.get("staleExpected"), 0));
        run.setWarning(report.get("message") == null ? null : String.valueOf(report.get("message")));
        Long elapsedMs = report.get("elapsedMs") instanceof Number n ? n.longValue() : null;
        run.setElapsedMs(elapsedMs);
        run.setStartedAt(LocalDateTime.now().minusNanos(
                report.get("elapsedMs") instanceof Number n ? n.longValue() * 1_000_000 : 0));
        run.setFinishedAt(LocalDateTime.now());
        run.setCreatedBy(RequestUser.SYSTEM);
        return run;
    }

    private static int intOf(Object value, int fallback) {
        return value instanceof Number n ? n.intValue() : fallback;
    }

    // ==================== 用例列表 ====================

    /** 用例表格：搜索/筛选（落空/低相关/失效/待确认/停用）+ 最近一次运行的 recall@5。 */
    public EvalCasePageVo listCases(String setId, String scopeKbId, String filter, String keyword, int page, int size) {
        String scope = scopeKbId == null || scopeKbId.isBlank() ? null : scopeKbId.trim();
        RetrievalEvalSet set = resolveCaseSet(setId, scope);
        if (set == null) {
            // 无评估集时 set 必须回 null：Map.of 不收 null 值（线上空库走进这里会直接 NPE 500）
            // 无评估集时 set=null、counts 为空对象（与改造前逐键一致）
            return new EvalCasePageVo(0, 1, size, List.of(), null, Map.of());
        }
        List<RetrievalEvalCase> cases = catalog.casesOf(set.getId(), null);
        Map<String, Map<String, Object>> lastMetrics = lastMetricsMap(set);
        List<EvalCaseRowVo> rows = catalog.caseRows(cases, lastMetrics);
        EvalCaseCountsVo counts = EvalRunViews.counts(rows);
        String f = filter == null || filter.isBlank() ? "all" : filter;
        String kw = keyword == null ? "" : keyword.trim();
        List<EvalCaseRowVo> filtered = rows.stream()
                .filter(r -> matchesCaseFilter(r, f))
                .filter(r -> matchesKeyword(r, kw))
                .toList();
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 200);
        int from = Math.min(filtered.size(), (p - 1) * s);
        int to = Math.min(filtered.size(), from + s);
        return new EvalCasePageVo(filtered.size(), p, s, filtered.subList(from, to),
                EvalRunViews.set(set), counts);
    }

    private RetrievalEvalSet resolveCaseSet(String setId, String scope) {
        if (setId == null || setId.isBlank()) {
            return catalog.activeSet(scope);
        }
        return setMapper.selectById(setId);
    }

    private static boolean matchesKeyword(EvalCaseRowVo r, String kw) {
        if (kw.isEmpty()){ return true; }
        if (String.valueOf(r.question()).contains(kw)){ return true; }
        return r.expectedTitles() != null && r.expectedTitles().stream()
                .anyMatch(t -> String.valueOf(t).contains(kw));
    }

    private static boolean matchesCaseFilter(EvalCaseRowVo r, String f) {
        return switch (f) {
            case "pending" -> Integer.valueOf(1).equals(r.needsReview());
            case "runnable" -> Integer.valueOf(1).equals(r.enabled())
                    && Integer.valueOf(0).equals(r.needsReview())
                    && "answerable_in_scope".equals(r.answerability());
            case "evaluable" -> Integer.valueOf(1).equals(r.enabled())
                    && Integer.valueOf(0).equals(r.needsReview());
            case "answerable_in_scope", "unanswerable_in_scope", "out_of_scope", "permission_denied",
                "false_premise" ->
                    f.equals(r.answerability());
            case "miss" -> r.lastRecall5() != null && r.lastRecall5() == 0;
            case "low" -> r.lastRecall5() != null && r.lastRecall5() > 0 && r.lastRecall5() < 0.5;
            case "stale" -> "stale".equals(r.quality());
            case "unverified" -> "unverified".equals(r.quality());
            case "verified" -> "verified".equals(r.quality());
            case "disabled" -> Integer.valueOf(0).equals(r.enabled());
            case "regression" -> hasRegressionTag(r);
            default -> true;
        };
    }

    private static boolean hasRegressionTag(EvalCaseRowVo row) {
        return row != null && row.tags() != null && row.tags().contains(RetrievalEvalCatalogService.REGRESSION_TAG);
    }

    private Map<String, Map<String, Object>> lastMetricsMap(RetrievalEvalSet set) {
        Map<String, Map<String, Object>> out = new HashMap<>();
        List<RetrievalEvalRun> runs = runMapper.selectList(new LambdaQueryWrapper<RetrievalEvalRun>()
                .eq(RetrievalEvalRun::getSetId, set.getId())
                .ne(RetrievalEvalRun::getStatus, "running")
                .orderByDesc(RetrievalEvalRun::getCreateTime)
                .last("LIMIT 1"));
        if (runs.isEmpty()){ return out; }
        RetrievalEvalRun run = runs.get(0);
        String g = EvalRunViews.firstGroupName(run);
        for (RetrievalEvalResult r : resultMapper.selectList(new LambdaQueryWrapper<RetrievalEvalResult>()
                .eq(RetrievalEvalResult::getRunId, run.getId())
                .eq(g != null, RetrievalEvalResult::getGroupName, g))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("recall5", EvalRunViews.recall5(r));
            m.put("firstRank", r.getFirstRank());
            out.put(r.getCaseId(), m);
        }
        return out;
    }

    // ==================== 历史 / 详情 ====================

    public EvalRunPageVo listRuns(int page, int size, String setId) {
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 100);
        RetrievalEvalSet set = setId == null || setId.isBlank() ? catalog.activeSet(null) : setMapper.selectById(setId);
        LambdaQueryWrapper<RetrievalEvalRun> qw = new LambdaQueryWrapper<>();
        if (set != null){ qw.eq(RetrievalEvalRun::getSetId, set.getId()); }
        long total = runMapper.selectCount(qw);
        List<RetrievalEvalRun> rows = runMapper.selectList(qw
                .orderByDesc(RetrievalEvalRun::getCreateTime)
                .last("LIMIT " + ((p - 1) * s) + "," + s));
        List<EvalRunSummaryVo> outRows = rows.stream()
                .map(r -> EvalRunViews.runSummary(r, set != null && r.getId().equals(set.getBaselineRunId())))
                .toList();
        return new EvalRunPageVo(total, p, s, outRows, EvalRunViews.set(set));
    }

    public EvalRunDetailVo runDetail(String runId) {
        RetrievalEvalRun run = runMapper.selectById(runId);
        if (run == null){ throw new BizException(404, "运行不存在"); }
        RetrievalEvalSet set = setMapper.selectById(run.getSetId());
        return new EvalRunDetailVo(
                EvalRunEntityVo.from(run),
                EvalRunViews.set(set),
                EvalRunViews.toGroupList(run.getGroupsJson()),
                EvalRunViews.parseObject(run.getMetricsJson()),
                EvalRunViews.parseObject(run.getSegmentsJson()),
                EvalRunViews.parseArray(run.getTimedOutGroups()),
                runner.progress(runId),
                EvalRunViews.gateOf(run),
                refTitlesOfSet(set),
                run.getDone(),
                run.getTotal());
    }

    /** 某组逐题结果（分页），供实验明细与跨次对比使用。 */
    public EvalResultsPageVo resultsOf(String runId, String group, int page, int size) {
        RetrievalEvalRun run = runMapper.selectById(runId);
        if (run == null){ throw new BizException(404, "运行不存在"); }
        String g = group;
        if (g == null || g.isBlank()){ g = EvalRunViews.firstGroupName(run); }
        LambdaQueryWrapper<RetrievalEvalResult> qw = new LambdaQueryWrapper<RetrievalEvalResult>()
                .eq(RetrievalEvalResult::getRunId, runId)
                .eq(g != null, RetrievalEvalResult::getGroupName, g);
        long total = resultMapper.selectCount(qw);
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 500);
        List<RetrievalEvalResult> rows = resultMapper.selectList(qw
                .orderByAsc(RetrievalEvalResult::getCreateTime)
                .last("LIMIT " + ((p - 1) * s) + "," + s));
        return new EvalResultsPageVo(total, p, s, g,
                rows.stream().map(EvalRunViews::resultRow).toList(),
                refTitlesOfSet(setMapper.selectById(run.getSetId())));
    }

    public EvalCancelVo cancelRun(String runId) {
        RetrievalEvalRun run = runMapper.selectById(runId);
        if (run == null){ throw new BizException(404, "运行不存在"); }
        if (!"running".equals(run.getStatus())){ throw new BizException("该运行已结束（" + run.getStatus() + "）"); }
        boolean active = runner.cancel(runId);
        if (!active) {
            run.setStatus("cancelled");
            run.setError("已取消：运行不在当前实例（可能刚重启），已完成结果保留");
            run.setFinishedAt(LocalDateTime.now());
            runMapper.updateById(run);
        }
        return new EvalCancelVo(true, runId);
    }

    public EvalBaselineVo setBaseline(String runId) {
        RetrievalEvalRun run = runMapper.selectById(runId);
        if (run == null){ throw new BizException(404, "运行不存在"); }
        if (!"succeeded".equals(run.getStatus()) && !"partial".equals(run.getStatus())) {
            throw new BizException("基线必须是一次已完成且有结果的运行");
        }
        RetrievalEvalSet set = setMapper.selectById(run.getSetId());
        if (set == null){ throw new BizException(404, "评估集不存在"); }
        set.setBaselineRunId(runId);
        setMapper.updateById(set);
        return new EvalBaselineVo(runId);
    }

    // ==================== 对比 ====================

    public EvalCompareVo compare(String runAId, String runBId, String groupName) {
        RetrievalEvalRun a = runMapper.selectById(runAId);
        RetrievalEvalRun b = runMapper.selectById(runBId);
        if (a == null || b == null){ throw new BizException(404, "要对比的运行不存在"); }
        String ga = groupName == null || groupName.isBlank() ? EvalRunViews.firstGroupName(a) : groupName;
        String gb = groupName == null || groupName.isBlank() ? EvalRunViews.firstGroupName(b) : groupName;
        Map<String, RetrievalEvalResult> ra = resultsByQuestion(a.getId(), ga);
        Map<String, RetrievalEvalResult> rb = resultsByQuestion(b.getId(), gb);
        Set<String> keys = new LinkedHashSet<>();
        keys.addAll(ra.keySet());
        keys.addAll(rb.keySet());
        int[] counts = new int[3];
        List<EvalCompareRowVo> rows = new ArrayList<>();
        for (String key : keys) {
            rows.add(compareRow(ra.get(key), rb.get(key), counts));
        }
        rows.sort((x, y) -> Integer.compare(verdictOrder(x), verdictOrder(y)));
        boolean setChanged = !same(a.getSetId(), b.getSetId());
        String conclusion = compareConclusion(counts[0], counts[1]);
        return new EvalCompareVo(EvalRunViews.runSummary(a, null), EvalRunViews.runSummary(b, null), rows,
                new EvalCompareCountsVo(counts[0], counts[1], counts[2]), setChanged, conclusion);
    }

    private static EvalCompareRowVo compareRow(RetrievalEvalResult x, RetrievalEvalResult y, int[] counts) {
        int ar = firstRank(x);
        int br = firstRank(y);
        String verdict = RetrievalEvalMetrics.verdict(ar, br);
        tallyVerdict(verdict, counts);
        return new EvalCompareRowVo(
                y != null ? y.getQuestion() : x.getQuestion(),
                ar,
                br,
                EvalRunViews.recall5(x),
                EvalRunViews.recall5(y),
                verdict,
                compareError(x, y));
    }

    private static int firstRank(RetrievalEvalResult r) {
        return r == null || r.getFirstRank() == null ? 0 : r.getFirstRank();
    }

    private static void tallyVerdict(String verdict, int[] counts) {
        if ("better".equals(verdict)) {
            counts[0]++;
        } else if ("worse".equals(verdict)) {
            counts[1]++;
        } else {
            counts[2]++;
        }
    }

    private static String compareError(RetrievalEvalResult x, RetrievalEvalResult y) {
        if (y != null && y.getError() != null) {
            return y.getError();
        }
        return x == null ? null : x.getError();
    }

    private static String compareConclusion(int better, int worse) {
        if (better == 0 && worse == 0) {
            return "两次运行逐题排名持平";
        }
        if (worse == 0) {
            return "B 有 " + better + " 题变好，没有题目变差";
        }
        if (better == 0) {
            return "B 有 " + worse + " 题变差，建议先定位退化题";
        }
        return "B 改善 " + better + " 题、退化 " + worse + " 题，需结合题重要性判断";
    }

    // ==================== 总览 ====================

    private static int verdictOrder(EvalCompareRowVo row) {
        return "better".equals(row.verdict()) ? 1 : "worse".equals(row.verdict()) ? 0 : 2;
    }

    private static boolean same(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    public EvalOverviewVo overview(String scopeKbId) {
        RetrievalEvalSet set = catalog.activeSet(scopeKbId);
        EvalSetDetailVo detail = catalog.detail(set, false);
        String judgeModel = configService.get("eval.judgeModel");
        Map<String, Object> auto = evaluationService.lastAutoReport();
        // 自动体检始终覆盖全部知识库（runScheduledCheck 用 activeSet(null)），
        // 因此对比基准必须是全局指纹；否则切到单库会把「作用域不同」误报成「配置已变更」。
        String currentFingerprint = runner.configFingerprint(null);
        boolean paramsStale = isParamsStale(auto, currentFingerprint);
        EvalScheduleVo schedule = new EvalScheduleVo(
                configService.getInt("eval.autoIntervalMs", 86_400_000),
                configService.getDouble("eval.autoThresholdPct", 10.0));

        if (set == null) {
            return EvalRunViews.emptyOverview(new EvalOverviewCtx(
                detail, judgeModel, auto, currentFingerprint, paramsStale, schedule));
        }
        List<RetrievalEvalRun> runs = latestRuns(set.getId());
        RetrievalEvalRun last = runs.isEmpty() ? null : runs.get(0);
        RetrievalEvalRun baseline = set.getBaselineRunId() == null
                ? null : runMapper.selectById(set.getBaselineRunId());
        List<EvalTrendPointVo> trend = buildTrend(runs);

        Map<String, Map<String, Object>> lastMetrics = new HashMap<>();
        List<EvalIssueRowVo> miss = new ArrayList<>();
        List<EvalIssueRowVo> low = new ArrayList<>();
        collectIssues(last, lastMetrics, miss, low);
        List<RetrievalEvalCase> caseEntities = catalog.casesOf(set.getId(), null);
        List<EvalCaseRowVo> rows = catalog.caseRows(caseEntities, lastMetrics);
        List<EvalCaseRowVo> stale = rows.stream().filter(r -> "stale".equals(r.quality())).toList();
        int unverified = (int) rows.stream().filter(r -> "unverified".equals(r.quality())).count();
        return EvalRunViews.overview(new EvalOverviewCtx(
                EvalRunViews.set(set), detail, judgeModel, auto, currentFingerprint, paramsStale, schedule,
                last == null ? null : EvalRunViews.runSummary(last, null),
                baseline == null ? null : EvalRunViews.runSummary(baseline, null),
                trend, EvalRunViews.issues(miss, low, stale, unverified),
                last == null ? Map.of() : EvalRunViews.parseObject(last.getMetricsJson()),
                last == null ? null : EvalRunViews.gateOf(last),
                last != null && "running".equals(last.getStatus()) ? runner.progress(last.getId()) : null));
    }

    private static boolean isParamsStale(Map<String, Object> auto, String currentFingerprint) {
        Object storedFingerprint = auto == null ? null : auto.get("configFingerprint");
        return storedFingerprint != null
                && !String.valueOf(storedFingerprint).equals(currentFingerprint);
    }

    private List<RetrievalEvalRun> latestRuns(String setId) {
        return runMapper.selectList(new LambdaQueryWrapper<RetrievalEvalRun>()
                .eq(RetrievalEvalRun::getSetId, setId)
                .orderByDesc(RetrievalEvalRun::getCreateTime)
                .last("LIMIT 20"));
    }

    private static List<EvalTrendPointVo> buildTrend(List<RetrievalEvalRun> runs) {
        List<EvalTrendPointVo> trend = new ArrayList<>();
        for (int i = runs.size() - 1; i >= 0; i--) {
            RetrievalEvalRun r = runs.get(i);
            Map<String, Object> m = EvalRunViews.parseObject(r.getMetricsJson());
            trend.add(new EvalTrendPointVo(r.getId(), r.getCreateTime(), r.getStatus(), r.getTriggerKind(),
                    m.get("recall@5"), m.get("MRR"), m.get("hitRate"), m.get("nDCG@10")));
        }
        return trend;
    }

    private void collectIssues(RetrievalEvalRun last, Map<String, Map<String, Object>> lastMetrics,
                               List<EvalIssueRowVo> miss, List<EvalIssueRowVo> low) {
        if (last == null || "running".equals(last.getStatus())) {
            return;
        }
        String g = EvalRunViews.firstGroupName(last);
        List<RetrievalEvalResult> rows = resultMapper.selectList(new LambdaQueryWrapper<RetrievalEvalResult>()
                .eq(RetrievalEvalResult::getRunId, last.getId())
                .eq(g != null, RetrievalEvalResult::getGroupName, g)
                .orderByAsc(RetrievalEvalResult::getCreateTime));
        for (RetrievalEvalResult r : rows) {
            collectIssueRow(r, lastMetrics, miss, low);
        }
    }

    private static void collectIssueRow(RetrievalEvalResult r, Map<String, Map<String, Object>> lastMetrics,
                                        List<EvalIssueRowVo> miss, List<EvalIssueRowVo> low) {
        String type = r.getAnswerability() == null ? "answerable_in_scope" : r.getAnswerability();
        if (!"answerable_in_scope".equals(type)){ return; }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("recall5", EvalRunViews.recall5(r));
        m.put("firstRank", r.getFirstRank());
        lastMetrics.put(r.getCaseId(), m);
        if (r.getFirstRank() == null || r.getFirstRank() == 0) {
            miss.add(EvalRunViews.issueRow(r));
        } else if (EvalRunViews.recall5(r) < 0.5) {
            low.add(EvalRunViews.issueRow(r));
        }
    }

    // ==================== 导出 ====================
    // （参数组「灰度应用」已随检索全局默认值层退役（2026-11-14）：全局槽位没了，apply 无处可写。
    //   评估扫参本身保留——扫参走线程覆盖，对库级参数仍然有效。）

    public EvalExportRunVo exportRun(String runId, String format) {
        RetrievalEvalRun run = runMapper.selectById(runId);
        if (run == null){ throw new BizException(404, "运行不存在"); }
        List<RetrievalEvalResult> rows = resultMapper.selectList(new LambdaQueryWrapper<RetrievalEvalResult>()
                .eq(RetrievalEvalResult::getRunId, runId)
                .orderByAsc(RetrievalEvalResult::getGroupName)
                .orderByAsc(RetrievalEvalResult::getCreateTime));
        String content;
        String filename;
        if ("md".equalsIgnoreCase(format)) {
            StringBuilder sb = new StringBuilder();
            sb.append("# 检索评估报告\n\n");
            sb.append("- 运行：").append(run.getId()).append("\n");
            sb.append("- 时间：").append(run.getCreateTime()).append("\n");
            sb.append("- 状态：").append(run.getStatus()).append("\n");
            sb.append("- 指标：").append(run.getMetricsJson()).append("\n\n");
            sb.append("| 参数组 | 类型 | 问题 | 命中 | recall@5 | MRR | 首个命中排名 |\n|---|---|---|---|---|---|---|\n");
            for (RetrievalEvalResult r : rows) {
                boolean answerable = r.getAnswerability() == null
                        || "answerable_in_scope".equals(r.getAnswerability());
                sb.append("| ").append(safe(r.getGroupName()))
                        .append(" | ")
                            .append(safe(r.getAnswerability() == null ? "answerable_in_scope" : r.getAnswerability()))
                        .append(" | ").append(safe(r.getQuestion()))
                        .append(" | ").append(r.getHitCount()).append("/").append(r.getExpectedCount())
                        .append(" | ").append(answerable ? EvalRunViews.recall5(r) : "—")
                        .append(" | ").append(answerable ? r.getMrr() : "—")
                        .append(" | ").append(answerable ? r.getFirstRank() : "—").append(" |\n");
            }
            content = sb.toString();
            filename = "retrieval-eval-" + runId + ".md";
        } else {
            StringBuilder sb = new StringBuilder("\ufeff参数组,类型,问题,期望块数,命中数,recall@5,MRR,首个命中排名,充分性,备注\n");
            for (RetrievalEvalResult r : rows) {
                boolean answerable = r.getAnswerability() == null
                        || "answerable_in_scope".equals(r.getAnswerability());
                sb.append(csv(r.getGroupName())).append(',')
                        .append(csv(r.getAnswerability() == null
                                ? "answerable_in_scope" : r.getAnswerability())).append(',')
                        .append(csv(r.getQuestion())).append(',')
                        .append(r.getExpectedCount()).append(',')
                        .append(r.getHitCount()).append(',')
                        .append(answerable ? EvalRunViews.recall5(r) : "").append(',')
                        .append(answerable ? r.getMrr() : "").append(',')
                        .append(answerable ? r.getFirstRank() : "").append(',')
                        .append(r.getJudgeCovered() == null ? "" : (r.getJudgeCovered() == 1 ? "足以" : "不足")).append(',')
                        .append(csv(r.getError())).append('\n');
            }
            content = sb.toString();
            filename = "retrieval-eval-" + runId + ".csv";
        }
        return new EvalExportRunVo(filename, content);
    }

    // ==================== 工具 ====================

    private List<RetrievalEvaluationService.EvalParams> parseGroups(JSONObject body) {
        List<RetrievalEvaluationService.EvalParams> groups = new ArrayList<>();
        JSONArray arr = body == null ? null : body.getJSONArray("groups");
        if (arr == null){ return groups; }
        for (int i = 0; i < arr.size(); i++) {
            JSONObject o = arr.getJSONObject(i);
            groups.add(new RetrievalEvaluationService.EvalParams(
                    o.getString("name") == null ? "组" + (i + 1) : o.getString("name"),
                    o.getString("mode") == null ? "normal" : o.getString("mode"),
                    o.getDouble("vectorWeight"), o.getDouble("keywordWeight"),
                    o.getDouble("vecThreshold"), o.getInteger("keywordLimit"), o.getInteger("topK"),
                    o.getBoolean("rerankEnabled"), o.getString("lowConfidencePolicy"), o.getDouble("top1Floor")));
        }
        return groups;
    }

    private List<Integer> parseKs(JSONObject body) {
        List<Integer> ks = new ArrayList<>();
        if (body != null && body.getJSONArray("kList") != null) {
            for (Object k : body.getJSONArray("kList")){ ks.add(Integer.parseInt(String.valueOf(k))); }
        }
        if (ks.isEmpty()){ ks = List.of(5, 10, 20); }
        return ks.stream().distinct().sorted().toList();
    }

    private Map<String, RetrievalEvalResult> resultsByQuestion(String runId, String group) {
        Map<String, RetrievalEvalResult> out = new LinkedHashMap<>();
        for (RetrievalEvalResult r : resultMapper.selectList(new LambdaQueryWrapper<RetrievalEvalResult>()
                .eq(RetrievalEvalResult::getRunId, runId)
                .eq(group != null, RetrievalEvalResult::getGroupName, group)
                .orderByAsc(RetrievalEvalResult::getCreateTime))) {
            out.putIfAbsent(r.getQuestion(), r);
        }
        return out;
    }

    private Map<String, Object> refTitlesOfSet(RetrievalEvalSet set) {
        if (set == null){ return Map.of(); }
        Set<String> knowledgeIds = new LinkedHashSet<>();
        Set<String> docIds = new LinkedHashSet<>();
        for (RetrievalEvalCase c : catalog.casesOf(set.getId(), null)) {
            knowledgeIds.addAll(catalog.parseIds(c.getExpectedKnowledgeIds()));
            docIds.addAll(catalog.parseIds(c.getExpectedDocIds()));
        }
        return catalog.resolveTitles(knowledgeIds, docIds);
    }

    private Map<String, Object> paramMap(RetrievalEvaluationService.EvalParams p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", p.name());
        m.put("mode", p.mode());
        m.put("vectorWeight", p.vectorWeight());
        m.put("keywordWeight", p.keywordWeight());
        m.put("vecThreshold", p.vecThreshold());
        m.put("keywordLimit", p.keywordLimit());
        m.put("topK", p.topK());
        // 只有显式 false 才下发覆盖（见 RetrievalEvaluationService.toOverrides）：true 与 null
        // 的运行行为完全相同，把三态都写进指纹会让等价参数算出不同的 paramsId
        m.put("rerankEnabled", Boolean.FALSE.equals(p.rerankEnabled()) ? Boolean.FALSE : null);
        m.put("lowConfidencePolicy", p.lowConfidencePolicy());
        m.put("top1Floor", p.top1Floor());
        return m;
    }

    private String fingerprint(List<RetrievalEvaluationService.EvalParams> groups) {
        return RetrievalEvalConfigFingerprint.hash(
                JSON.toJSONString(groups.stream().map(this::paramMap).toList()));
    }

    private static String safe(String s) {
        return s == null ? "" : s.replace("|", "\\|");
    }

    private static String csv(String s) {
        return "\"" + String.valueOf(s == null ? "" : s).replace("\"", "\"\"") + "\"";
    }

    private static Double num(Object o) {
        if (o == null){ return null; }
        try {
            return Double.parseDouble(String.valueOf(o));
        } catch (Exception e) {
            return null;
        }
    }
}
