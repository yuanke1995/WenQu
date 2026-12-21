package com.wenqu.ai.service;

import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.mapper.RetrievalEvalRunMapper;
import com.wenqu.ai.model.RetrievalEvalCase;
import com.wenqu.ai.model.RetrievalEvalRun;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 检索评估结果汇总协作者：把各参数组结果组装成摘要/分段/基线指标，并回填运行终态字段。
 *
 * <p>从 {@link RetrievalEvalRunner} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class RetrievalEvalReportAssembler {

    private final RetrievalEvalRunMapper runMapper;
    private final RetrievalEvalCaseSegmentsBuilder segmentsBuilder;

    /** 收口产物：已回填字段的运行行（null 表示运行行已不存在）与基线指标。 */
    public record FinishedRun(RetrievalEvalRun run, Map<String, Object> bestMetrics) {}

    /** 汇总各组结果、回填运行行终态字段，返回更新后的运行行与基线指标（不落库）。 */
    public FinishedRun finish(String runId, long start, boolean cancelled, int done, int total,
                              RetrievalEvalGroupExecutor.GroupRunOutcome outcome,
                              RetrievalEvaluationService.Revalidated revalidated,
                              List<RetrievalEvalCase> caseEntities,
                              Map<String, RetrievalEvalCase> caseById, List<Integer> ks) {
        Map<String, String> caseToTag = caseToTags(caseEntities);
        RetrievalEvalCaseSegmentsBuilder.CaseSegments caseSeg = segmentsBuilder.build(caseEntities);
        List<Map<String, Object>> summaries = new ArrayList<>();
        Map<String, Object> allSegments = new LinkedHashMap<>();
        for (RetrievalEvalGroupExecutor.GroupExec exec : outcome.execs()) {
            summaries.add(buildSummary(exec, caseById, caseToTag, caseSeg, ks, allSegments));
        }
        Map<String, Object> bestMetrics = bestMetrics(outcome.execs());
        boolean anySuccess = outcome.execs().stream().anyMatch(e -> e.result() != null);

        RetrievalEvalRun update = runMapper.selectById(runId);
        if (update == null){ return new FinishedRun(null, Map.of()); }
        update.setStatus(resolveStatus(cancelled, anySuccess, outcome.timedOut()));
        update.setDone(done);
        update.setTotal(total);
        update.setElapsedMs(System.currentTimeMillis() - start);
        update.setFinishedAt(LocalDateTime.now());
        update.setStaleExpected(revalidated.stale());
        update.setTimedOutGroups(JSON.toJSONString(outcome.timedOut()));
        update.setGroupsJson(JSON.toJSONString(summaries));
        update.setMetricsJson(JSON.toJSONString(bestMetrics));
        update.setSegmentsJson(JSON.toJSONString(allSegments));
        applyWarning(update, cancelled, done, total, revalidated, outcome.timedOut());
        if (!anySuccess && !cancelled) {
            update.setStatus("failed");
            update.setError("所有参数组均执行失败");
        }
        return new FinishedRun(update, bestMetrics);
    }

    /** 用例 id → 首个标签（无标签归入"未分类"），供分段指标使用。 */
    private static Map<String, String> caseToTags(List<RetrievalEvalCase> caseEntities) {
        Map<String, String> caseToTag = new HashMap<>();
        for (RetrievalEvalCase c : caseEntities) {
            List<String> tags = RetrievalEvalRunner.parseIds(c.getTags());
            caseToTag.put(c.getId(), tags.isEmpty() ? "未分类" : tags.get(0));
        }
        return caseToTag;
    }

    /** 单个参数组的结果摘要（含指标、分段、置信区间），并把分段写入 allSegments。 */
    private Map<String, Object> buildSummary(RetrievalEvalGroupExecutor.GroupExec exec,
                                             Map<String, RetrievalEvalCase> caseById,
                                             Map<String, String> caseToTag,
                                             RetrievalEvalCaseSegmentsBuilder.CaseSegments caseSeg,
                                             List<Integer> ks, Map<String, Object> allSegments) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("name", exec.name());
        summary.put("mode", exec.mode());
        summary.put("params", paramsMap(exec.params()));
        summary.put("elapsedMs", exec.elapsedMs());
        summary.put("timedOut", exec.timedOut());
        summary.put("error", exec.error());
        if (exec.result() != null) {
            appendResultSummary(summary, exec, caseById, caseToTag, caseSeg, ks, allSegments);
        } else {
            summary.put("metrics", Map.of());
            summary.put("ci", Map.of());
            summary.put("caseCount", 0);
        }
        return summary;
    }

    /** 成功分组才有的指标与分段字段。 */
    private static void appendResultSummary(Map<String, Object> summary,
                                            RetrievalEvalGroupExecutor.GroupExec exec,
                                            Map<String, RetrievalEvalCase> caseById,
                                            Map<String, String> caseToTag,
                                            RetrievalEvalCaseSegmentsBuilder.CaseSegments caseSeg,
                                            List<Integer> ks, Map<String, Object> allSegments) {
        List<RetrievalEvaluationService.CaseResult> ciCases = exec.result().cases().stream()
                .filter(c -> isAnswerableInScope(caseById.get(c.id())))
                .toList();
        summary.put("metrics", exec.result().metrics());
        summary.put("caseCount", exec.result().cases().size());
        summary.put("retrievalCaseCount", ciCases.size());
        summary.put("layers", exec.result().layers());
        summary.put("ci", RetrievalEvalMetrics.bootstrapCi(ciCases, ks, 400));
        summary.put("judgeScore", exec.judgeScore());
        Map<String, Object> seg = new LinkedHashMap<>();
        seg.put("byTag", RetrievalEvalMetrics.segments(exec.result().cases(), caseToTag, ks));
        seg.put("byKb", RetrievalEvalMetrics.segments(exec.result().cases(), caseSeg.kb(), ks));
        seg.put("byDocType", RetrievalEvalMetrics.segments(exec.result().cases(), caseSeg.docType(), ks));
        allSegments.put(exec.name(), seg);
    }

    /** 是否纳入置信区间统计：缺失来源或 answerability 为空时默认可答。 */
    private static boolean isAnswerableInScope(RetrievalEvalCase source) {
        if (source == null) { return true; }
        String answerability = source.getAnswerability() == null
                ? "answerable_in_scope" : source.getAnswerability();
        return "answerable_in_scope".equals(answerability);
    }

    /** 首个有指标的成功分组的指标作为基线。 */
    private static Map<String, Object> bestMetrics(List<RetrievalEvalGroupExecutor.GroupExec> execs) {
        Map<String, Object> bestMetrics = new LinkedHashMap<>();
        for (RetrievalEvalGroupExecutor.GroupExec exec : execs) {
            if (exec.result() != null && !exec.result().metrics().isEmpty()) {
                bestMetrics.putAll(exec.result().metrics());
                break;
            }
        }
        return bestMetrics;
    }

    /** 终态解析：取消 > 全部失败 > 部分超时 > 成功。 */
    private static String resolveStatus(boolean cancelled, boolean anySuccess, List<String> timedOut) {
        if (cancelled){ return "cancelled"; }
        if (!anySuccess){ return "failed"; }
        return timedOut.isEmpty() ? "succeeded" : "partial";
    }

    /** 终态警告文案：取消 / 失效期望块 / 超时参数组。 */
    private static void applyWarning(RetrievalEvalRun update, boolean cancelled, int done, int total,
                                     RetrievalEvaluationService.Revalidated revalidated,
                                     List<String> timedOut) {
        if (cancelled) {
            update.setWarning("已取消：已完成 " + done + "/" + total + " 条，结果保留");
        } else if (revalidated.stale() > 0 || revalidated.skipped() > 0) {
            update.setWarning("失效期望块 " + revalidated.stale() + " 个已剔除"
                    + (revalidated.skipped() > 0 ? "，" + revalidated.skipped() + " 条用例因期望块全失效跳过" : ""));
        } else if (!timedOut.isEmpty()) {
            update.setWarning("超时参数组：" + String.join("、", timedOut));
        }
    }

    private static Map<String, Object> paramsMap(RetrievalEvaluationService.EvalParams p) {
        if (p == null){ return Map.of(); }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("vectorWeight", p.vectorWeight());
        m.put("keywordWeight", p.keywordWeight());
        m.put("vecThreshold", p.vecThreshold());
        m.put("keywordLimit", p.keywordLimit());
        m.put("topK", p.topK());
        m.put("rerankEnabled", p.rerankEnabled());
        m.put("lowConfidencePolicy", p.lowConfidencePolicy());
        m.put("top1Floor", p.top1Floor());
        return m;
    }
}
