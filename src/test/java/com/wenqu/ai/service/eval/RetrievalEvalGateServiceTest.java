package com.wenqu.ai.service.eval;

import java.util.List;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import com.wenqu.ai.vo.eval.EvalGateInput;
import com.wenqu.ai.vo.eval.GateConfig;

class RetrievalEvalGateServiceTest {

    private static final GateConfig CFG =
            new GateConfig(30, 80, 0.05);

    @Test
    void eligibleAndStableRunPasses() {
        Map<String, Object> gate = evaluate(new GateScenario(metrics(0.80, 0.70, 0.10), metrics(0.80, 0.70, 0.10),
                40, 36, "kb-1", "base-1"));
        assertThat(gate.get("status")).isEqualTo("pass");
        assertThat(gate.get("eligible")).isEqualTo(true);
    }

    @Test
    void eligibleRecallDropBlocks() {
        Map<String, Object> gate = evaluate(new GateScenario(metrics(0.70, 0.70, 0.10), metrics(0.80, 0.70, 0.10),
                40, 36, "kb-1", "base-1"));
        assertThat(gate.get("status")).isEqualTo("blocked");
        assertThat(String.valueOf(gate.get("summary"))).contains("recall@5");
        assertThat(breaches(gate)).extracting(c -> c.get("key")).containsExactly("recall@5");
    }

    @Test
    void eligibleNdcgDropBlocks() {
        Map<String, Object> gate = evaluate(new GateScenario(metrics(0.80, 0.60, 0.10), metrics(0.80, 0.70, 0.10),
                40, 36, "kb-1", "base-1"));
        assertThat(gate.get("status")).isEqualTo("blocked");
        assertThat(breaches(gate)).extracting(c -> c.get("key")).containsExactly("nDCG@10");
    }

    @Test
    void falseAnswerRiseBlocksWhenEligible() {
        Map<String, Object> gate = evaluate(new GateScenario(metrics(0.80, 0.70, 0.16), metrics(0.80, 0.70, 0.10),
                40, 36, "kb-1", "base-1"));
        assertThat(gate.get("status")).isEqualTo("blocked");
        assertThat(breaches(gate)).extracting(c -> c.get("key")).containsExactly("falseAnswerRate");
    }

    @Test
    void smallSampleOnlyWarns() {
        Map<String, Object> gate = evaluate(new GateScenario(metrics(0.60, 0.50, 0.10), metrics(0.80, 0.70, 0.10),
                5, 5, "kb-1", "base-1"));
        assertThat(gate.get("status")).isEqualTo("warn");
        assertThat(gate.get("eligible")).isEqualTo(false);
        assertThat(String.valueOf(gate.get("summary"))).contains("仅告警");
    }

    @Test
    void lowVerifiedRateOnlyWarns() {
        Map<String, Object> gate = evaluate(new GateScenario(metrics(0.60, 0.50, 0.10), metrics(0.80, 0.70, 0.10),
                40, 30, "kb-1", "base-1"));
        assertThat(gate.get("status")).isEqualTo("warn");
        assertThat(gate.get("eligible")).isEqualTo(false);
    }

    @Test
    void exactlyAtThresholdIsNotABreach() {
        Map<String, Object> gate = evaluate(new GateScenario(metrics(0.75, 0.65, 0.10), metrics(0.80, 0.70, 0.10),
                40, 36, "kb-1", "base-1"));
        assertThat(gate.get("status")).isEqualTo("pass");
        assertThat(breaches(gate)).isEmpty();
    }

    @Test
    void firstRunWithoutBaselineIsInsufficient() {
        Map<String, Object> gate = evaluate(new GateScenario(metrics(0.80, 0.70, 0.10), Map.of(),
                40, 36, "kb-1", null));
        assertThat(gate.get("status")).isEqualTo("insufficient");
        assertThat(String.valueOf(gate.get("summary"))).contains("暂无基线");
    }

    @Test
    void globalScopeNeverEntersFormalGate() {
        Map<String, Object> gate = evaluate(new GateScenario(metrics(0.80, 0.70, 0.10), metrics(0.80, 0.70, 0.10),
                40, 36, null, "base-1"));
        assertThat(gate.get("status")).isEqualTo("insufficient");
        assertThat(String.valueOf(gate.get("summary"))).contains("全库探索");
    }

    private record GateScenario(Map<String, Double> current, Map<String, Double> baseline,
                                int caseCount, int verifiedCount,
                                String scopeKbId, String baselineRunId) {
    }

    private static Map<String, Object> evaluate(GateScenario scenario) {
        return RetrievalEvalGateService.evaluate(new EvalGateInput(
                scenario.current(), scenario.baseline(),
                layers(scenario.current().get("falseAnswerRate")),
                layers(scenario.baseline().get("falseAnswerRate")),
                scenario.caseCount(), scenario.verifiedCount(),
                scenario.scopeKbId(), scenario.baselineRunId(), CFG));
    }

    private static Map<String, Double> metrics(double recall5, double ndcg10, double falseAnswerRate) {
        return Map.of("recall@5", recall5, "nDCG@10", ndcg10, "falseAnswerRate", falseAnswerRate);
    }

    /** 纯函数只读 abstention.falseAnswerRate；这里给同一值搭最小 layers 结构。 */
    private static Map<String, Object> layers(Double falseAnswerRate) {
        if (falseAnswerRate == null) {
            return Map.of();
        }
        return Map.of("abstention", Map.of("metrics", Map.of("falseAnswerRate", falseAnswerRate)));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> breaches(Map<String, Object> gate) {
        List<Map<String, Object>> checks = (List<Map<String, Object>>) gate.get("checks");
        return checks.stream().filter(c -> Boolean.TRUE.equals(c.get("breach"))).toList();
    }
}
