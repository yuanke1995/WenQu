package com.wenqu.ai.service.retrieval;

import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.service.DocumentMetaCache;
import com.wenqu.ai.service.HybridRetrievalService;
import com.wenqu.ai.service.KnowledgeBaseService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 检索调试的检索阶段：关键词命中 → 向量命中 → 合并（改写两路可并行）与诊断信息，
 * 并写入 keywordHits / vectorHits / merged / retrievalDiag。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class RetrievalDebugRetrieval {

    private final HybridRetrievalService hybridRetrievalService;
    private final DocumentMetaCache documentMetaCache;
    private final KnowledgeMapper knowledgeMapper;
    private final KnowledgeBaseService kbService;

    /** 执行三路检索并回填响应 Map，返回合并后的候选列表供重排/门限阶段使用。 */
    public List<HybridRetrievalService.Hit> collect(RetrievalDebugContext ctx, Map<String, Object> result) {
        var kwDocs = hybridRetrievalService.keywordSearch(ctx.query(), ctx.diag(), 0, ctx.filter());
        result.put("keywordHits", kwDocs.stream()
                .map(k -> RetrievalDebugHitViews.keywordHit(k, documentMetaCache)).toList());
        var vectorDocs = hybridRetrievalService.vectorSearch(ctx.query(), ctx.diag(), ctx.kbIds(), ctx.filter());
        result.put("vectorHits", vectorDocs.stream()
                .map(doc -> RetrievalDebugHitViews.vectorHit(doc, documentMetaCache, knowledgeMapper)).toList());
        List<HybridRetrievalService.Hit> merged = merge(ctx);
        result.put("merged", merged.stream()
                .map(h -> RetrievalDebugHitViews.hitMap(h, documentMetaCache)).toList());
        result.put("retrievalDiag", diagMap(ctx.diag()));
        return merged;
    }

    private List<HybridRetrievalService.Hit> merge(RetrievalDebugContext ctx) {
        List<HybridRetrievalService.Hit> merged = ctx.rewriteApplied()
                ? hybridRetrievalService.searchMulti(List.of(ctx.rewriteQuery(), ctx.query()), ctx.diag(),
                        ctx.kbIds(), false, ctx.filter())
                : hybridRetrievalService.search(ctx.query(), ctx.diag(), ctx.kbIds(), false, ctx.filter());
        if (ctx.kbIds() != null) {
            // 库界现在已并进 filter 同时约束两条召回路；这里保留一次文档级复核，
            // 用于对照实验时把「库范围内文档」与命中结果对齐（手动块不在文档表内，会被这里剔掉）
            Set<String> scopeDocs = new HashSet<>(kbService.docIdsOf(new ArrayList<>(ctx.kbIds())));
            merged = merged.stream()
                    .filter(h -> h.docId() != null && scopeDocs.contains(h.docId()))
                    .toList();
        }
        return merged;
    }

    private Map<String, Object> diagMap(HybridRetrievalService.RetrievalDiag diag) {
        Map<String, Object> diagOut = new LinkedHashMap<>();
        diagOut.put("metaFiltered", diag.getMetaFiltered());
        diagOut.put("filterPushdown", diag.filterPushdown());
        diagOut.put("keywordEngine", diag.keywordEngine());
        diagOut.put("graphExpanded", diag.getGraphExpanded());
        diagOut.put("aclPushdownError", diag.aclPushdownError());
        diagOut.put("subQueries", diag.subQueries());
        return diagOut;
    }
}
