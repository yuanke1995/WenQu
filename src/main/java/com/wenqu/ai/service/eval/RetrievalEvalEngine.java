package com.wenqu.ai.service.eval;

import com.wenqu.ai.service.retrieval.HybridRetrievalService.Hit;
import com.wenqu.ai.service.eval.RetrievalEvaluationService.CaseResult;
import com.wenqu.ai.service.eval.RetrievalEvaluationService.EvalCase;
import com.wenqu.ai.service.eval.RetrievalEvaluationService.EvalParams;
import com.wenqu.ai.service.eval.RetrievalEvaluationService.GroupResult;
import com.wenqu.ai.service.eval.RetrievalEvaluationService.HitInfo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import com.wenqu.ai.service.knowledge.KbRetrievalParamService;
import com.wenqu.ai.service.retrieval.HybridRetrievalService;
import com.wenqu.ai.service.retrieval.QuerySplitter;
import com.wenqu.ai.service.retrieval.RerankService;
import com.wenqu.ai.service.retrieval.RetrievalGate;

/**
 * 检索评估的执行引擎：单题检索/重排/分域门、逐题命中计算与组内聚合。
 *
 * <p>从 {@link RetrievalEvaluationService} 拆出，供批量运行、追问改写与自动体检共用同一口径。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RetrievalEvalEngine {

    /** 单题检索结果 + 生产检索门判定（gateKept=过门候选数，lowConfidence=仅 top1 保底）。 */
    record SearchOutcome(List<HitInfo> hits, int gateKept, boolean lowConfidence) {
    }

    private final HybridRetrievalService retrievalService;
    private final QuerySplitter querySplitter;
    private final RerankService rerankService;
    private final KbRetrievalParamService kbRetrievalParams;

    /** 一个参数组的执行输入。 */
    record RunSpec(EvalParams params, List<EvalCase> cases, List<Integer> ks,
                   Set<String> deprecatedIds, List<String> violations,
                   BooleanSupplier cancelled, Consumer<CaseResult> onCase,
                   Collection<String> scopeKbIds) {
    }

    /**
     * 跑一个参数组。cancelled 在每个 case 之间检查（异步运行取消用）；
     * onCase 用于逐题落库/推进度，传 null 表示只聚合结果。
     */
    GroupResult runGroup(RunSpec spec) {
        EvalParams params = spec.params();
        List<EvalCase> cases = spec.cases();
        List<Integer> ks = spec.ks();
        Set<String> deprecatedIds = spec.deprecatedIds();
        List<String> violations = spec.violations();
        BooleanSupplier cancelled = spec.cancelled();
        Consumer<CaseResult> onCase = spec.onCase();
        Collection<String> scopeKbIds = spec.scopeKbIds();
        List<CaseResult> caseResults = new ArrayList<>();
        for (EvalCase c : cases) {
            if ((cancelled != null && cancelled.getAsBoolean()) || Thread.currentThread().isInterrupted()){ break; }
            SearchOutcome outcome = searchHitsWithGate(c.question(), params.mode(), scopeKbIds);
            List<HitInfo> hits = outcome.hits();
            // 弃用断言：命中里出现已弃用文档的知识块 → violation
            for (HitInfo h : hits) {
                if (deprecatedIds.contains(h.knowledgeId())) {
                    violations.add(c.id() + "(" + truncate(c.question(), 30) + ") 命中已弃用知识块 " + h.knowledgeId());
                }
            }
            CaseResult result = computeCase(c, hits, outcome.gateKept(), outcome.lowConfidence(), ks);
            caseResults.add(result);
            if (onCase != null){ onCase.accept(result); }
        }
        return new GroupResult(params.name(), params.mode(), params,
              computeMetrics(cases, caseResults, ks), caseResults,
                RetrievalEvalLayerMetrics.build(cases, caseResults, ks));
    }

    /** 执行检索（normal 单路 / multi 多路合并），可选重排 */
    public List<HitInfo> searchHits(String question, String mode, Collection<String> scopeKbIds) {
        return toHitInfos(rerankRaw(question, mode, scopeKbIds));
    }

    /** 评估运行口径：检索 + 重排 + 生产检索门判定（门只用于分层代理指标，不改 recall 的命中面）。 */
    private SearchOutcome searchHitsWithGate(String question, String mode, Collection<String> scopeKbIds) {
        List<Hit> merged = rerankRaw(question, mode, scopeKbIds);
        boolean rerankActive = merged.stream().anyMatch(h -> h.rerankScore() != null);
        RetrievalGate.Result gate = RetrievalGate.applyPerKb(merged, rerankActive, kbRetrievalParams::forKb);
        return new SearchOutcome(toHitInfos(merged), gate.kept().size(), gate.lowConfidence());
    }

    private List<Hit> rerankRaw(String question, String mode, Collection<String> scopeKbIds) {
        List<Hit> merged;
        if ("multi".equalsIgnoreCase(mode)) {
            merged = multiSearch(question, scopeKbIds);
        } else {
            merged = retrievalService.search(question, null, scopeKbIds);
        }
        return rerankHits(merged, question);
    }

    private List<HitInfo> toHitInfos(List<Hit> merged) {
        return merged.stream()
                .map(h -> new HitInfo(h.knowledgeId(), h.docId(), h.title(), h.score(),
                        h.rerankScore(), h.kbId()))
                .toList();
    }

    /** 评估口径的重排 + HitInfo 投影（与生产同源：库绑了模型才重排，失败回退融合分） */
    public List<HitInfo> rerankForEval(List<Hit> merged, String query) {
        return toHitInfos(rerankHits(merged, query));
    }

    private List<Hit> rerankHits(List<Hit> merged, String query) {
        try {
            final List<Hit> candidates = merged;
            List<String> hitKbIds = candidates.stream().map(Hit::kbId).toList();
            List<Hit> ranked = kbRetrievalParams.withRerankModel(
                    null, hitKbIds, () -> rerankService.rank(candidates, query));
            if (ranked != null){ merged = ranked; }
        } catch (Exception e) {
            log.debug("[Eval] 重排失败回退: {}", e.getMessage());
        }
        return merged;
    }

    /** 深度思考多路近似：确定性拆子问题后委托生产入口 searchMulti（并行 + 超时降级 + 多路共识加分）。
     * 多路合并直接复用生产实现，评测口径与生产同源，避免两处实现漂移。 */
    private List<Hit> multiSearch(String question, Collection<String> scopeKbIds) {
        return retrievalService.searchMulti(querySplitter.split(question), null, scopeKbIds);
    }

    public CaseResult computeCase(EvalCase c, List<HitInfo> hits, List<Integer> ks) {
        return computeCase(c, hits, hits.size(), false, ks);
    }

    public CaseResult computeCase(EvalCase c, List<HitInfo> hits, int gateKept,
                           boolean lowConfidence, List<Integer> ks) {
        Set<String> expected = new HashSet<>(c.expectedKnowledgeIds());
        Map<String, Double> recallAtK = new LinkedHashMap<>();
        for (int k : ks) {
            int hit = 0;
            int limit = Math.min(k, hits.size());
            for (int i = 0; i < limit; i++) {
                if (expected.contains(hits.get(i).knowledgeId())){ hit++; }
            }
            recallAtK.put("recall@" + k, expected.isEmpty() ? 1.0 : (double) hit / expected.size());
        }
        double mrr = 0;
        int firstRank = 0;
        Map<String, Integer> hitRanks = new LinkedHashMap<>();
        for (int i = 0; i < hits.size(); i++) {
            String kid = hits.get(i).knowledgeId();
            if (!expected.contains(kid)){ continue; }
            hitRanks.putIfAbsent(kid, i + 1);
            if (firstRank == 0) {
                firstRank = i + 1;
                mrr = 1.0 / firstRank;
            }
        }
        return new CaseResult(c.id(), c.question(), c.expectedKnowledgeIds(), hits, recallAtK, mrr,
                firstRank, hitRanks, gateKept, lowConfidence);
    }

    public Map<String, Double> computeMetrics(List<EvalCase> cases, List<CaseResult> caseResults,
                                       List<Integer> ks) {
        Map<String, Double> metrics = new LinkedHashMap<>();
        Map<String, EvalCase> caseById = new HashMap<>();
        for (EvalCase c : cases){ caseById.put(c.id(), c); }
        List<CaseResult> answerable = caseResults.stream()
                .filter(r -> {
                    EvalCase c = caseById.get(r.id());
                    return c == null || c.answerable();
                })
                .toList();
        if (answerable.isEmpty()){ return metrics; }
        for (int k : ks) {
            double avg = answerable.stream().mapToDouble(c -> c.recallAtK()
                .getOrDefault("recall@" + k, 0.0)).average().orElse(0);
            metrics.put("recall@" + k, round3(avg));
        }
        double avgMrr = answerable.stream().mapToDouble(CaseResult::mrr).average().orElse(0);
        metrics.put("MRR", round3(avgMrr));
        long hitCases = answerable.stream().filter(c -> c.mrr() > 0).count();
        metrics.put("hitRate", round3((double) hitCases / answerable.size()));
        double ndcg = answerable.stream()
                .mapToDouble(r -> {
                    EvalCase c = caseById.get(r.id());
                    return c == null ? 0 : RetrievalEvalMetrics.ndcgAtK(r, c.relevance(), 10);
                })
                .average().orElse(0);
        metrics.put("nDCG@10", round3(ndcg));
        return metrics;
    }

    private static String truncate(String s, int max) {
        if (s == null){ return ""; }
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static double round3(double v) {
        return Math.round(v * 1000) / 1000.0;
    }
}
