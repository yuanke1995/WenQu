package com.wenqu.ai.service.eval;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 检索评估分层指标（P2）：有答案题看检索，无答案题看拒答风险，越界题看路由风险，权限题看泄漏风险。
 *
 * <p>当前评估只跑检索、不跑生成，因此拒答/路由/权限三层是<b>检索侧代理指标</b>：
 * 用生产同源 {@link RetrievalGate} 判定「这批候选会不会进入模型上下文」，
 * 而不是断言模型最终一定回答/拒答。界面必须把这层口径说清楚，避免把代理指标误读成答案正确率。</p>
 */
public final class RetrievalEvalLayerMetrics {

    private RetrievalEvalLayerMetrics() {
    }

    public static Map<String, Object> build(List<RetrievalEvaluationService.EvalCase> cases,
                                            List<RetrievalEvaluationService.CaseResult> results,
                                            List<Integer> ks) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, RetrievalEvaluationService.EvalCase> caseById = new HashMap<>();
        if (cases != null) {
            for (var c : cases){
                caseById.put(c.id(), c);
                }
        }

        List<RetrievalEvaluationService.CaseResult> answerable = new ArrayList<>();
        List<RetrievalEvaluationService.CaseResult> unanswerable = new ArrayList<>();
        List<RetrievalEvaluationService.CaseResult> routing = new ArrayList<>();
        List<RetrievalEvaluationService.CaseResult> permission = new ArrayList<>();
        if (results != null) {
            for (var r : results) {
                var c = caseById.get(r.id());
                String type = c == null || c.answerability() == null
                        ? "answerable_in_scope" : c.answerability();
                switch (type) {
                    case "unanswerable_in_scope" -> unanswerable.add(r);
                    case "out_of_scope", "false_premise" -> routing.add(r);
                    case "permission_denied" -> permission.add(r);
                    default -> answerable.add(r);
                }
            }
        }

        out.put("retrieval", retrievalBlock(answerable, caseById, ks));
        out.put("abstention", riskBlock(unanswerable, "abstainAccuracy", "falseAnswerRate"));
        out.put("routing", riskBlock(routing, "routeAccuracy", "wrongRecallRate"));
        out.put("permission", permissionBlock(permission, caseById));
        return out;
    }

    private static Map<String, Object> retrievalBlock(
            List<RetrievalEvaluationService.CaseResult> cases,
            Map<String, RetrievalEvaluationService.EvalCase> caseById,
            List<Integer> ks) {
        Map<String, Object> block = base(cases.size());
        if (cases.isEmpty()) {
            block.put("metrics", Map.of());
            return block;
        }
        Map<String, Double> metrics = RetrievalEvalMetrics.aggregate(cases, ks);
        double ndcg = cases.stream()
                .mapToDouble(r -> {
                    var c = caseById.get(r.id());
                    return c == null ? 0 : RetrievalEvalMetrics.ndcgAtK(r, c.relevance(), 10);
                })
                .average().orElse(0);
        metrics.put("nDCG@10", RetrievalEvalMetrics.round3(ndcg));
        block.put("metrics", metrics);
        block.put("note", "只统计有答案题；无答案/越界/权限题不进入 recall 分母");
        return block;
    }

    /**
     * 拒答 / 路由共用：过门（gateKept>0 且非低置信保底）视为「可能被当成有证据」，
     * 过门为空或仅 top1 保底视为「检索层已给出拒答/路由信号」。
     */
    private static Map<String, Object> riskBlock(List<RetrievalEvaluationService.CaseResult> cases,
                                                 String accuracyKey, String riskKey) {
        Map<String, Object> block = base(cases.size());
        if (cases.isEmpty()) {
            block.put("metrics", Map.of());
            return block;
        }
        long empty = cases.stream().filter(r -> r.gateKept() == 0).count();
        long low = cases.stream().filter(RetrievalEvaluationService.CaseResult::lowConfidence).count();
        long strong = cases.stream().filter(r -> r.gateKept() > 0 && !r.lowConfidence()).count();
        long safe = empty + low;
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put(accuracyKey, ratio(safe, cases.size()));
        metrics.put(riskKey, ratio(strong, cases.size()));
        metrics.put("emptyResultRate", ratio(empty, cases.size()));
        metrics.put("lowConfidenceRate", ratio(low, cases.size()));
        block.put("metrics", metrics);
        block.put("note", "检索侧代理：过门为空或仅低置信保底，视为会拒答/路由");
        return block;
    }

    private static Map<String, Object> permissionBlock(
            List<RetrievalEvaluationService.CaseResult> cases,
            Map<String, RetrievalEvaluationService.EvalCase> caseById) {
        Map<String, Object> block = base(cases.size());
        List<RetrievalEvaluationService.CaseResult> detectable = cases.stream()
                .filter(r -> hasForbidden(caseById.get(r.id()))).toList();
        block.put("detectableCount", detectable.size());
        if (detectable.isEmpty()) {
            block.put("metrics", Map.of());
            block.put("note", "权限题未标 forbidden qrel，无法判断泄漏；只统计候选条数");
            return block;
        }
        long leak = detectable.stream().filter(r -> leaks(r, caseById.get(r.id()))).count();
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("leakRate", ratio(leak, detectable.size()));
        metrics.put("blockRate", ratio(detectable.size() - leak, detectable.size()));
        block.put("metrics", metrics);
        block.put("note", "forbidden 块出现在候选命中中即计泄漏（检索侧，不等到答案生成）");
        return block;
    }

    private static boolean hasForbidden(RetrievalEvaluationService.EvalCase c) {
        if (c == null || c.relevance() == null){ return false; }
        return c.relevance().values().stream().anyMatch(v -> v != null && v < 0);
    }

    private static boolean leaks(RetrievalEvaluationService.CaseResult r,
                                 RetrievalEvaluationService.EvalCase c) {
        if (c == null || c.relevance() == null){ return false; }
        for (var hit : r.hits()) {
            Integer rel = c.relevance().get(hit.knowledgeId());
            if (rel != null && rel < 0){ return true; }
        }
        return false;
    }

    private static Map<String, Object> base(int caseCount) {
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("caseCount", caseCount);
        return block;
    }

    private static double ratio(long numerator, long denominator) {
        return denominator <= 0 ? 0 : RetrievalEvalMetrics.round3((double) numerator / denominator);
    }
}
