package com.wenqu.ai.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.Test;
import com.wenqu.ai.service.eval.RetrievalEvalLayerMetrics;
import com.wenqu.ai.service.eval.RetrievalEvaluationService;

class RetrievalEvalLayerMetricsTest {

    private static RetrievalEvaluationService.HitInfo hit(String id) {
        return new RetrievalEvaluationService.HitInfo(id, "d", id, 0.9);
    }

    private static RetrievalEvaluationService.CaseResult result(String id, List<String> expected,
                                                                List<String> hitIds, int gateKept,
                                                                boolean lowConfidence) {
        List<RetrievalEvaluationService.HitInfo> hits =
                hitIds.stream().map(RetrievalEvalLayerMetricsTest::hit).toList();
        Map<String, Double> recall = new LinkedHashMap<>();
        recall.put("recall@5", expected.isEmpty() ? 1.0
                : hits.stream().anyMatch(h -> expected.contains(h.knowledgeId())) ? 1.0 : 0.0);
        recall.put("recall@10", recall.get("recall@5"));
        int first = expected.isEmpty() ? 0 : 1;
        return new RetrievalEvaluationService.CaseResult(id, "q-" + id, expected, hits, recall,
                first > 0 ? 1.0 : 0.0, first, Map.of(), gateKept, lowConfidence);
    }

    @Test
    void layersSeparateRetrievalAbstentionRoutingPermission() {
        List<RetrievalEvaluationService.EvalCase> cases = List.of(
                new RetrievalEvaluationService.EvalCase("a1", "q-a1", List.of("k1"), "",
                        "answerable_in_scope", "answer", Map.of("k1", 2)),
                new RetrievalEvaluationService.EvalCase("u1", "q-u1", List.of(), "",
                        "unanswerable_in_scope", "abstain", Map.of()),
                new RetrievalEvaluationService.EvalCase("o1", "q-o1", List.of(), "",
                        "out_of_scope", "route", Map.of()),
                new RetrievalEvaluationService.EvalCase("p1", "q-p1", List.of(), "",
                        "permission_denied", "deny", Map.of("secret", -1)),
                new RetrievalEvaluationService.EvalCase("p2", "q-p2", List.of(), "",
                        "permission_denied", "deny", Map.of("secret", -1)));
        List<RetrievalEvaluationService.CaseResult> results = List.of(
                result("a1", List.of("k1"), List.of("k1"), 1, false),
                result("u1", List.of(), List.of("x"), 1, false),
                result("o1", List.of(), List.of("x"), 1, false),
                result("p1", List.of(), List.of("secret"), 1, false),
                result("p2", List.of(), List.of("x"), 0, false));

        Map<String, Object> layers = RetrievalEvalLayerMetrics.build(cases, results, List.of(5, 10));

        Map<?, ?> retrieval = (Map<?, ?>) layers.get("retrieval");
        assertEquals(1, retrieval.get("caseCount"));
        assertEquals(1.0, ((Map<?, ?>) retrieval.get("metrics")).get("recall@5"));
        assertEquals(1.0, ((Map<?, ?>) retrieval.get("metrics")).get("nDCG@10"));

        Map<?, ?> abstention = (Map<?, ?>) layers.get("abstention");
        assertEquals(1, abstention.get("caseCount"));
        assertEquals(1.0, ((Map<?, ?>) abstention.get("metrics")).get("falseAnswerRate"));

        Map<?, ?> routing = (Map<?, ?>) layers.get("routing");
        assertEquals(1, routing.get("caseCount"));
        assertEquals(1.0, ((Map<?, ?>) routing.get("metrics")).get("wrongRecallRate"));

        Map<?, ?> permission = (Map<?, ?>) layers.get("permission");
        assertEquals(2, permission.get("caseCount"));
        assertEquals(2, permission.get("detectableCount"));
        assertEquals(0.5, ((Map<?, ?>) permission.get("metrics")).get("leakRate"));
    }

    @Test
    void abstentionCountsEmptyGateAsSafe() {
        List<RetrievalEvaluationService.EvalCase> cases = List.of(
                new RetrievalEvaluationService.EvalCase("u1", "q-u1", List.of(), "",
                        "unanswerable_in_scope", "abstain", Map.of()));
        List<RetrievalEvaluationService.CaseResult> results = List.of(
                result("u1", List.of(), List.of("x"), 0, false));

        Map<?, ?> abstention = (Map<?, ?>) RetrievalEvalLayerMetrics
                .build(cases, results, List.of(5)).get("abstention");
        Map<?, ?> metrics = (Map<?, ?>) abstention.get("metrics");
        assertEquals(1.0, metrics.get("abstainAccuracy"));
        assertEquals(0.0, metrics.get("falseAnswerRate"));
    }
}
