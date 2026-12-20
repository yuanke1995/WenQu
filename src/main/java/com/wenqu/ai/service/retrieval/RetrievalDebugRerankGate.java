package com.wenqu.ai.service.retrieval;

import com.wenqu.ai.service.DocumentMetaCache;
import com.wenqu.ai.service.HybridRetrievalService;
import com.wenqu.ai.service.KbRetrievalParamService;
import com.wenqu.ai.service.KnowledgeBaseService;
import com.wenqu.ai.service.RerankService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 检索调试的后半段：每库生效参数、重排（与生产同一入口）与相关性门/最终上下文/被排除候选。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class RetrievalDebugRerankGate {

    /** 与 ChatService 保持一致：最终上下文条数（重排区间由 RerankService 单一持有，此处不再复刻） */
    private static final int MAX_CONTEXT_HITS = 8;

    private final RerankService rerankService;
    private final KbRetrievalParamService kbRetrievalParams;
    private final KnowledgeBaseService kbService;
    private final DocumentMetaCache documentMetaCache;

    /** 依次写入 kbParams / rerank* / reranked / contextGate / finalContext / excluded。 */
    public void apply(RetrievalDebugContext ctx, List<HybridRetrievalService.Hit> merged,
                      Map<String, Object> result) {
        Set<String> hitKbIds = putKbParams(ctx.kbIds(), merged, result);
        List<HybridRetrievalService.Hit> reranked = rerank(ctx, merged, hitKbIds, result);
        result.put("reranked", reranked.stream()
                .map(h -> RetrievalDebugHitViews.hitMap(h, documentMetaCache)).toList());
        applyGate(ctx.kbIds(), reranked, result);
    }

    /** 每库生效参数：只列本轮真正命中的库；返回命中库集合供重排按库取模型。 */
    private Set<String> putKbParams(Collection<String> kbIds, List<HybridRetrievalService.Hit> merged,
                                    Map<String, Object> result) {
        Map<String, Object> kbParams = new LinkedHashMap<>();
        Set<String> hitKbIds = merged.stream().map(HybridRetrievalService.Hit::kbId)
                .filter(id -> id != null && !id.isBlank())
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (!hitKbIds.isEmpty()) {
            kbRetrievalParams.forScope(kbIds).forEach((id, p) -> {
                if (!hitKbIds.contains(id)) {
                    return;
                }
                Map<String, Object> m = new LinkedHashMap<>();
                var kb = kbService.get(id);
                m.put("name", kb == null ? id : kb.getName());
                m.put("vecThreshold", p.vecThreshold());
                m.put("vectorWeight", p.vectorWeight());
                m.put("keywordWeight", p.keywordWeight());
                m.put("rerankModel", p.rerankModel() == null ? "" : p.rerankModel());
                m.put("rerankMinHits", p.rerankMinHits());
                m.put("rerankMaxHits", p.rerankMaxHits());
                m.put("vectorTopK", p.vectorTopK());
                m.put("keywordLimit", p.keywordLimit());
                m.put("minContextScore", p.minContextScore());
                m.put("minFusionScore", p.minFusionScore());
                m.put("lowConfidencePolicy", p.lowConfidencePolicy());
                m.put("top1Floor", p.top1Floor());
                m.put("configured", kb != null && kb.getQueryParams() != null && !kb.getQueryParams().isBlank());
                kbParams.put(id, m);
            });
        }
        result.put("kbParams", kbParams);
        return hitKbIds;
    }

    /** 重排判定与执行（RerankService.rank 内含完整口径）。 */
    private List<HybridRetrievalService.Hit> rerank(RetrievalDebugContext ctx,
                                                    List<HybridRetrievalService.Hit> merged,
                                                    Set<String> hitKbIds, Map<String, Object> result) {
        List<HybridRetrievalService.Hit> reranked = merged;
        String reason = kbRetrievalParams.withRerankModel(ctx.kbIds(), hitKbIds,
                rerankService::debugUnavailableReason);
        if (reason != null) {
            result.put("rerankApplied", false);
            result.put("rerankSkipReason", reason);
        } else if (merged.size() < 2) {
            result.put("rerankApplied", false);
            result.put("rerankSkipReason", "命中过少（<2）无需重排");
        } else {
            final List<HybridRetrievalService.Hit> candidates = merged;
            reranked = kbRetrievalParams.withRerankModel(ctx.kbIds(), hitKbIds,
                    () -> rerankService.rank(candidates, ctx.query()));
            boolean applied = reranked.stream().anyMatch(h -> h.rerankScore() != null);
            result.put("rerankApplied", applied);
            if (!applied) {
                result.put("rerankSkipReason", "命中过少（< rerank.minHits）或服务不可用，未重排");
            } else if (reranked.size() > merged.size()) {
                result.put("rerankNote", "候选 " + merged.size() + " 条，与生产同口径重排头部");
            }
        }
        return reranked;
    }

    /** 最终上下文（Top 8 相关性门）与被排除候选。 */
    private void applyGate(Collection<String> kbIds, List<HybridRetrievalService.Hit> reranked,
                           Map<String, Object> result) {
        var gatePs = kbRetrievalParams.forScope(kbIds);
        var defP = kbRetrievalParams.defaults();
        List<HybridRetrievalService.Hit> gated = new ArrayList<>();
        int droppedByGate = 0;
        boolean rerankExecuted = Boolean.TRUE.equals(result.get("rerankApplied"));
        for (HybridRetrievalService.Hit h : reranked) {
            boolean hasRerank = h.rerankScore() != null;
            if (rerankExecuted && !hasRerank) {
                droppedByGate++;
                continue;
            }
            var p = gatePs.getOrDefault(h.kbId(), defP);
            double rankScore = hasRerank ? h.rerankScore() : h.score();
            double gate = hasRerank ? p.minContextScore() : p.minFusionScore();
            if (gate > 0 && rankScore < gate) {
                droppedByGate++;
                continue;
            }
            if (gated.size() >= MAX_CONTEXT_HITS) {
                break;
            }
            gated.add(h);
        }
        Map<String, Object> gateInfo = new LinkedHashMap<>();
        gateInfo.put("droppedByGate", droppedByGate);
        // 与生产仍有两处已知差别，写出来让看的人自己校正预期，而不是又当成 bug 去查：
        gateInfo.put("note", "面板对全部候选重排，生产只重排融合分 top rerank.maxHits——窗口大小不同会让面板数略多于实际；"
                + "单文档/单库配额与信息增益去冗这里不复刻（只减不增）。相关性门与未重排不得入场两条已同口径。");
        result.put("contextGate", gateInfo);
        result.put("finalContext", gated.stream()
                .map(h -> RetrievalDebugHitViews.hitMap(h, documentMetaCache)).toList());
        List<HybridRetrievalService.Hit> rest = new ArrayList<>(reranked);
        rest.removeAll(gated);
        result.put("excluded", rest.stream()
                .map(h -> RetrievalDebugHitViews.hitMap(h, documentMetaCache)).toList());
    }
}
