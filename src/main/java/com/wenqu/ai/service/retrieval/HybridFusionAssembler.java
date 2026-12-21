package com.wenqu.ai.service.retrieval;

import com.wenqu.ai.model.Knowledge;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.wenqu.ai.service.knowledge.GraphRagService;
import com.wenqu.ai.service.knowledge.KbRetrievalParamService;

/**
 * 混合检索的融合装配：向量与关键词两路分量按块所属库的权重加权合成、排序并做 GraphRAG 扩展。
 * 从 {@link HybridRetrievalService} 拆出，把高分支的融合/过滤细节集中到独立协作者。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class HybridFusionAssembler {

    private final GraphRagService graphRagService;

    /** 融合中间态：两路分量分开存，最后按块所属库的权重合成（权重逐库不同，不能先加权再合并） */
    private static final class FusedHit {
        private HybridRetrievalService.Hit hit;
        private String kbId;
        private double vec;
        private double kw;

        FusedHit(HybridRetrievalService.Hit hit, String kbId, double vec, double kw) {
            this.hit = hit;
            this.kbId = kbId;
            this.vec = vec;
            this.kw = kw;
        }
    }

    /** 融合输入：两路召回结果、资格集合、库级参数与诊断上下文 */
    record FusionInput(List<Document> vectorDocs, List<Knowledge> kwDocs,
                       Map<String, Knowledge> kidMap, Set<String> blockedDocIds,
                       Set<String> eligibleDocIds, Map<String, String> docKb,
                       Map<String, KbRetrievalParamService.Params> params,
                       KbRetrievalParamService.Params defaults,
                       HybridRetrievalService.RetrievalDiag diag, boolean requiresDoc,
                       Collection<String> scopeKbIds, RetrievalFilter ef) {
    }

    /** 融合两路召回并按块所属库权重打分，排序后做图扩展 */
    public List<HybridRetrievalService.Hit> fuse(FusionInput in) {
        Map<String, FusedHit> fused = new LinkedHashMap<>();
        // 5. 融合：先存两路归一化分量，最后按块所属库的权重合成
        //    向量命中：非生效文档（弃用/解析中/解析失败）跳过，与关键词路 status=0 语义一致
        //    附加索引命中（QA 问法/父子子块）：向量 id 不是知识块 id，kidMap 已解析回来源块——同一块可被块向量与
        //    多个附加向量同时命中，按 knowledgeId 合并保留最高向量分（与"双命中叠加"的关键词路互不干扰）
        for (Document doc : in.vectorDocs) {
            processVectorDoc(doc, fused, in);
        }
        // 关键词命中：与向量命中叠加（两路分量相加）；词频加权分 0~1
        for (Knowledge k : in.kwDocs) {
            processKeywordDoc(k, fused, in);
        }

        List<HybridRetrievalService.Hit> result = new ArrayList<>(fused.size());
        for (FusedHit f : fused.values()) {
            KbRetrievalParamService.Params p = in.params.getOrDefault(f.kbId, in.defaults);
            // 单路为空时分数为绝对加权和——向量单飞=vectorWeight×vecNorm，关键词单飞=keywordWeight×hitRate，
            // 两者同体系可直接比较排序；权重逐库取自库设置，留空继承全局
            result.add(f.hit.withScore(p.vectorWeight() * f.vec + p.keywordWeight() * f.kw));
        }
        result.sort((a, b) -> Double.compare(b.score(), a.score()));
        // GraphRAG 图扩展：按库级开关一跳补块（真实块衰减分并入，diag.graphExpanded 计数）
        // 扩展块与主检索命中同一份过滤条件，避免「主路筛掉、图路又塞回来」。
        try {
            result = graphRagService.expand(result, in.scopeKbIds, in.diag, in.ef);
        } catch (Exception e) {
            log.warn("[RAG] 图扩展失败（不影响主检索结果）: {}", e.getMessage());
        }
        return result;
    }

    /** 处理单条向量命中：资格判定 → 归一化 → 按 knowledgeId 合并保留最高向量分 */
    private void processVectorDoc(Document doc, Map<String, FusedHit> fused, FusionInput in) {
        Knowledge k = in.kidMap.get(String.valueOf(doc.getId()));
        boolean augHit = k != null && !String.valueOf(doc.getId()).equals(String.valueOf(k.getId()));
        String kid = augHit ? String.valueOf(k.getId()) : String.valueOf(doc.getId());
        String docId = k != null
            && k.getDocId() != null ? String.valueOf(k.getDocId()) : RetrievalEligibilityService.metadataDocId(doc);
        if (skipVectorDoc(doc, k, kid, docId, in)){ return; }
        // 向量的库门字段是 @kbId；RedisVectorStore 可能丢 metadata，退 docId→kbId 映射
        String kbId = resolveKbId(doc, docId, in.docKb);
        double vt = in.params.getOrDefault(kbId, in.defaults).vecThreshold();
        double vecNorm = RetrievalHitFactory.normalizeScore(parseScore(doc.getScore()), vt);
        HybridRetrievalService.Hit hit = augHit ? RetrievalHitFactory.buildAugHit(doc, k, kid, 0,
                kbId) : RetrievalHitFactory.buildHit(doc, k, kid, 0, kbId);
        FusedHit f = fused.get(kid);
        if (f == null) {
            fused.put(kid, new FusedHit(hit, kbId, vecNorm, 0));
        } else if (vecNorm > f.vec) {
            // 同一块的多次向量命中：保留向量分更高者（权重同库相同，等价于保留融合分更高者）
            f.hit = hit;
            f.vec = vecNorm;
        }
    }

    private String resolveKbId(Document doc, String docId, Map<String, String> docKb) {
        String kbId = RetrievalHitFactory.metadataKbId(doc);
        if (kbId == null || kbId.isBlank()){ kbId = docId == null || docId.isBlank() ? null : docKb.get(docId); }
        return kbId;
    }

    /** 处理单条关键词命中：资格判定 → 双命中叠加或新建融合项 */
    private void processKeywordDoc(Knowledge k, Map<String, FusedHit> fused, FusionInput in) {
        // 资格判定与向量路同口径（docId 为空的手动块在有文档级条件时剔除）
        String kDocId = k.getDocId() == null ? "" : String.valueOf(k.getDocId());
        if (skipKeywordDoc(k, kDocId, in)){ return; }
        String kbId = kDocId.isBlank() ? null : in.docKb.get(kDocId);
        double hitRate = k.getKwScore(); // 词频加权归一化分（0~1，替代原词元占比）
        FusedHit f = fused.get(String.valueOf(k.getId()));
        if (f == null) {
            fused.put(String.valueOf(k.getId()),
                    new FusedHit(RetrievalHitFactory.buildHit(k, 0, kbId), kbId, 0, hitRate));
        } else {
            // A1：双命中叠加——保留向量侧正文/标题，补 docId 与章节路径
            f.hit = RetrievalHitFactory.mergeHit(f.hit, RetrievalHitFactory.buildHit(k, 0, kbId));
            f.kw = hitRate;
            if (f.kbId == null){ f.kbId = kbId; }
        }
    }

    /** 向量命中资格判定：非生效/不可见/无文档归属（有文档级条件时）/已停用 → 跳过并记日志与诊断 */
    private boolean skipVectorDoc(Document doc, Knowledge k, String kid, String docId, FusionInput in) {
        if (docId != null && in.blockedDocIds.contains(docId)) {
            log.debug("[RAG] 跳过非生效文档命中: docId={} kid={}", docId, kid);
            return true;
        }
        // 资格判定：无文档行的手动块在有文档级条件时剔除（宁少不滥）；有文档行的按资格集合判
        if (docId == null || docId.isBlank()) {
            if (in.requiresDoc) {
                if (in.diag != null){ in.diag.addMetaFiltered(1); }
                log.debug("[RAG] 跳过无文档归属的手动块（本轮有文档级过滤）: kid={}", kid);
                return true;
            }
        } else if (!in.eligibleDocIds.contains(docId)) {
            log.debug("[RAG] 跳过不可见/不符合过滤条件的文档命中: docId={} kid={}", docId, kid);
            return true;
        }
        if (k != null && k.getStatus() != null && k.getStatus() == 1) {
            log.debug("[RAG] 跳过已停用知识块: kid={}", kid);
            return true;
        }
        return false;
    }

    /** 关键词命中资格判定（与向量路同口径） */
    private boolean skipKeywordDoc(Knowledge k, String kDocId, FusionInput in) {
        if (kDocId.isBlank()) {
            if (in.requiresDoc) {
                if (in.diag != null){ in.diag.addMetaFiltered(1); }
                log.debug("[RAG] 跳过无文档归属的手动块（关键词路，本轮有文档级过滤）: kid={}", k.getId());
                return true;
            }
        } else if (!in.eligibleDocIds.contains(kDocId)) {
            log.debug("[RAG] 跳过不可见/不符合过滤条件的文档命中（关键词路）: docId={} kid={}", kDocId, k.getId());
            return true;
        }
        return false;
    }

    private static double parseScore(Double score) {
        return score == null ? 0 : score;
    }
}
