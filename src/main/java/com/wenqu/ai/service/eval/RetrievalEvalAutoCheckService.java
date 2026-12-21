package com.wenqu.ai.service.eval;

import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.service.eval.RetrievalEvaluationService.AutoCheckOutcome;
import com.wenqu.ai.service.eval.RetrievalEvaluationService.EvalCase;
import com.wenqu.ai.service.eval.RetrievalEvaluationService.EvalResult;
import com.wenqu.ai.service.eval.RetrievalEvaluationService.EvalSet;
import com.wenqu.ai.service.eval.RetrievalEvaluationService.GroupResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.wenqu.ai.service.config.ConfigService;

/**
 * 检索评估自动体检：用当前线上参数跑全量评估集，与上期报告对比并落盘。
 *
 * <p>从 {@link RetrievalEvaluationService} 拆出，保持指标阈值、基线护栏与报告字段口径不变。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
class RetrievalEvalAutoCheckService {

    private final ConfigService configService;
    private final RetrievalEvalCatalogSupport catalogSupport;
    private final RetrievalEvalRunOrchestrator orchestrator;
    private final RetrievalAnswerEvalService answerEvalService;

    /**
     * 用"当前线上参数"跑全量评估集，与上期报告（config 键 eval.lastReport）对比核心指标：
     * 任一指标相对跌幅超阈值（eval.autoThresholdPct，默认 10%）→ status=decline（看板红黄灯依据）。
     * 评估集为空/无上期基线时不判退化，只记录现状。结果写回 eval.lastReport 供看板展示。
     */
    synchronized AutoCheckOutcome runAutoCheck(String configFingerprint) {
        long start = System.currentTimeMillis();
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("runTime", now());
        report.put("configFingerprint", configFingerprint);
        GroupResult group = null;
        try {
            EvalSet set = catalogSupport.load();
            if (set.cases().isEmpty()) {
                putEmptyReport(report);
            } else {
                // 单组"当前配置"（null 覆盖 = 完全跟随线上参数），固定 k=5/10 控制耗时
                EvalResult result = orchestrator.run(set.cases(), null, List.of(5, 10));
                group = result.groups().isEmpty() ? null : result.groups().get(0);
                if (group == null) {
                    putGroupFailed(report);
                } else {
                    populateGroupReport(report, set, result, group);
                }
            }
        } catch (Exception e) {
            log.warn("[FAIL-LOUD] 检索评估自动体检失败: {}", e.getMessage());
            report.put("status", "error");
            report.put("message", "自动体检执行异常：" + e.getMessage());
        }
        report.put("elapsedMs", System.currentTimeMillis() - start);
        configService.putInternal("eval.lastReport", JSON.toJSONString(report));
        log.info("[Eval] 自动体检完成: status={}, caseCount={}, elapsed={}ms",
                report.get("status"), report.get("caseCount"), report.get("elapsedMs"));
        return new AutoCheckOutcome(report, group);
    }

    private static void putEmptyReport(Map<String, Object> report) {
        report.put("status", "empty");
        report.put("caseCount", 0);
        report.put("message", "评估集没有已确认用例：先在诊断台完成人工确认（待复核题不参与体检）");
    }

    private static void putGroupFailed(Map<String, Object> report) {
        report.put("status", "error");
        report.put("message", "体检执行失败：参数组无结果（检索服务异常？）");
    }

    private void populateGroupReport(Map<String, Object> report, EvalSet set, EvalResult result,
                                     GroupResult group) {
        Map<String, Double> metrics = group.metrics();
        report.put("status", "ok");
        report.put("caseCount", group.cases().size());
        report.put("metrics", metrics);
        report.put("layers", group.layers());
        applyJudge(report, set);
        Object deprecatedOk = result.deprecatedCheck() == null ? null : result.deprecatedCheck().get("ok");
        report.put("deprecatedOk", deprecatedOk == null || Boolean.TRUE.equals(deprecatedOk));
        // 回放存活校验剔除的失效期望标签数（>0 = 知识库删除/重解析漂移，基线不再可比）
        report.put("staleExpected", result.staleExpected());
        if (!result.timedOutGroups().isEmpty()){ report.put("timedOut", result.timedOutGroups()); }
        // 与上期对比：同键指标相对变化（%），跌幅超阈值置 decline。
        // 基线护栏：对比仅在"评估集未变更"时有效——评估集是 generate 从历史问答回放生成的，
        // 重新生成后样本与上期不同，delta 失去可比性。用
        // generatedAt+version+caseCount 作为评估集标识，标识不同则本期记为新的基线，不做 delta 判定。
        String evalSetId = set.generatedAt() + "|v" + set.version() + "|" + set.cases().size();
        report.put("evalSetId", evalSetId);
        Map<String, Object> prev = parseReport(configService.get("eval.lastReport"));
        String prevEvalSetId = prev == null ? null : String.valueOf(prev.get("evalSetId"));
        Map<String, Double> prevMetrics = prev == null ? null : castMetrics(prev.get("metrics"));
        double thresholdPct = Math.max(1, configService.getDouble("eval.autoThresholdPct", 10.0));
        applyBaselineComparison(new BaselineInput(report, set, result, metrics, evalSetId, prevEvalSetId,
                prevMetrics, thresholdPct));
    }

    private void applyJudge(Map<String, Object> report, EvalSet set) {
        // LLM 评判检索充分性（可选增强，eval.judgeEnabled；对每个 case 判 top 命中是否足以回答）
        if (!configService.getBoolean("eval.judgeEnabled")) {
            return;
        }
        try {
            Double coverage = answerEvalService.judgeCoverage(set.cases().stream()
                    .filter(EvalCase::answerable).toList());
            if (coverage != null){ report.put("judgeScore", coverage); }
        } catch (Exception e) {
            log.warn("[Eval] 检索充分性评判失败: {}", e.getMessage());
        }
    }

    private record BaselineInput(Map<String, Object> report, EvalSet set, EvalResult result,
                                 Map<String, Double> metrics, String evalSetId, String prevEvalSetId,
                                 Map<String, Double> prevMetrics, double thresholdPct) {
    }

    private static void applyBaselineComparison(BaselineInput in) {
        Map<String, Object> report = in.report();
        EvalSet set = in.set();
        EvalResult result = in.result();
        Map<String, Double> metrics = in.metrics();
        String evalSetId = in.evalSetId();
        String prevEvalSetId = in.prevEvalSetId();
        Map<String, Double> prevMetrics = in.prevMetrics();
        double thresholdPct = in.thresholdPct();
        if (prevEvalSetId != null && !prevEvalSetId.equals(evalSetId)) {
            // 评估集已变更：基线不可比，本期直接作为新基线（metrics 照常记录供展示）
            report.put("message", "评估集已变更（生成于 " + set.generatedAt() + "，共 " + set.cases().size()
                    + " 条），本期作为新基线，下次起在此样本上对比");
            log.info("[Eval] 评估集已变更，本期作为新基线: {} -> {}", prevEvalSetId, evalSetId);
        } else if (prevMetrics == null || prevMetrics.isEmpty()) {
            report.put("message", "首期体检完成（暂无上期基线，" + metrics.size() + " 项指标）");
        } else if (result.staleExpected() > 0) {
            // 期望标签漂移：本期样本与上期不再同口径（删除/重解析让部分期望块失效被剔除），
            // delta 会误报下滑——本期直接作为新基线，与"评估集重新生成"护栏同语义
            report.put("message", "评估集有 " + result.staleExpected()
                    + " 个期望标签已失效被剔除（知识库删除/重解析？），本期作为新基线，下次起在此样本上对比");
            log.info("[Eval] 评估集期望标签漂移 {} 个，本期作为新基线: {}", result.staleExpected(), evalSetId);
        } else {
            applyDelta(report, metrics, prevMetrics, thresholdPct);
        }
    }

    private static void applyDelta(Map<String, Object> report, Map<String, Double> metrics,
                                   Map<String, Double> prevMetrics, double thresholdPct) {
        Map<String, Object> delta = new LinkedHashMap<>();
        List<String> declinedItems = new ArrayList<>();
        for (var e : metrics.entrySet()) {
            Double base = prevMetrics.get(e.getKey());
            if (base == null || base <= 0){ continue; }
            double rel = (e.getValue() - base) / base * 100.0;
            delta.put(e.getKey(), round3(rel));
            if (rel < -thresholdPct) {
                declinedItems.add(e.getKey() + " -" + round3(Math.abs(rel)) + "%");
            }
        }
        report.put("deltaPct", delta.isEmpty() ? null : delta);
        if (!declinedItems.isEmpty()) {
            report.put("status", "decline");
            report.put("message", "检索质量下滑（较上期）：" + String.join("、", declinedItems));
        } else {
            report.put("message", "各项指标较上期无显著下滑（阈值 " + (long) thresholdPct + "%）");
        }
    }

    /**
     * 最近一次自动体检报告（从未跑过返回 null）。
     * <p>参数指纹护栏已随检索全局默认值层退役（2026-11-14）：检索参数不再有全局层可改，
     * 评估集标识与期望标签漂移两道护栏仍覆盖「样本不可比」的情形。
     */
    Map<String, Object> lastAutoReport() {
        return parseReport(configService.get("eval.lastReport"));
    }

    /**
     * 运行历史落库后，把 runId 补写进最近一次自动体检报告。
     *
     * <p>报告在 {@link #runAutoCheck(String)} 内先落库，而运行行要到之后才创建，
     * 因此报告里的 runId 需要回填；看板靠它把「变更前那次体检」当作前后对比基线。</p>
     */
    void stampLastReportRunId(String runId) {
        if (runId == null || runId.isBlank()){ return; }
        Map<String, Object> report = lastAutoReport();
        if (report == null){ return; }
        report.put("runId", runId);
        configService.putInternal("eval.lastReport", JSON.toJSONString(report));
    }

    private static Map<String, Object> parseReport(String json) {
        if (json == null || json.isBlank()){ return null; }
        try {
            return JSON.parseObject(json);
        } catch (Exception e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Double> castMetrics(Object obj) {
        if (!(obj instanceof Map)){ return null; }
        Map<String, Double> out = new LinkedHashMap<>();
        ((Map<String, Object>) obj).forEach((k, v) -> {
            try {
                out.put(String.valueOf(k), Double.parseDouble(String.valueOf(v)));
            } catch (Exception ignored) {
            }
        });
        return out;
    }

    private static String now() {
        return LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
    }

    private static double round3(double v) {
        return Math.round(v * 1000) / 1000.0;
    }
}
