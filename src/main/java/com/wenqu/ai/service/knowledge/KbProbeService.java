package com.wenqu.ai.service.knowledge;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.kb.KbProbeVo;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.document.DocumentMetaCache;
import com.wenqu.ai.service.retrieval.HybridRetrievalService;
import com.wenqu.ai.service.retrieval.RerankService;
import com.wenqu.ai.service.user.UserConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 知识库试检索：只走检索/重排链路，不调用聊天模型，不产生回答费用。
 * 从 {@link KbInsightsService} 拆出；可读性校验由服务在入口完成。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KbProbeService {

    private final HybridRetrievalService hybridRetrievalService;
    private final RerankService rerankService;
    private final KbRetrievalParamService kbRetrievalParams;
    private final ConfigService configService;
    private final UserConfigService userConfigService;
    private final DocumentMetaCache documentMetaCache;
    private final KnowledgeBaseService kbService;

    /**
     * 试检索：返回 topK 命中与分数、命中判定、耗时、召回/重排规模、降级告警。
     */
    public KbProbeVo probe(String kbId, Map<String, Object> body) {
        String query = body.get("query") == null ? "" : String.valueOf(body.get("query")).trim();
        requireQuery(query);
        int topK = clampInt(body.get("topK"), 8, 1, 20);
        boolean wantRerank = parseWantRerank(body.get("rerank"));

        configService.putUserOverrides(userConfigService.overrides(RequestUser.uid()));
        try {
            return doProbe(kbId, query, topK, wantRerank);
        } finally {
            configService.clearUserOverrides();
        }
    }

    private void requireQuery(String query) {
        if (query.isEmpty()){ throw new BizException("请输入检索问题"); }
        if (query.length() > 2000){ throw new BizException("问题过长（上限 2000 字）"); }
    }

    private static boolean parseWantRerank(Object v) {
        return v == null || !("false".equalsIgnoreCase(String.valueOf(v)) || Integer.valueOf(0).equals(v));
    }

    private KbProbeVo doProbe(String kbId, String query, int topK, boolean wantRerank) {
        long t0 = System.currentTimeMillis();
        HybridRetrievalService.RetrievalDiag diag = new HybridRetrievalService.RetrievalDiag();
        List<HybridRetrievalService.Hit> merged =
                hybridRetrievalService.search(query, diag, List.of(kbId), false);
        long recallMs = System.currentTimeMillis() - t0;

        // 两路分量（仅试检索展示用）：fusion 内部不保留分量，这里按同一 query 再取一次。
        // 向量分必须按「知识块 id」汇总（QA/父子附加索引的 vector id 不是块 id，直接对 id 会全部落空）。
        Map<String, Double> vectorScores = collectVectorScores(query, kbId);
        Map<String, Double> keywordScores = collectKeywordScores(query);
        RerankOutcome ro = runRerank(kbId, query, merged, wantRerank);

        // 门值归库级检索参数（显式覆盖>库级 JSON>内置默认；试检索是单库语义，直接取该库）
        KbRetrievalParamService.Params kbP = kbRetrievalParams.forScope(List.of(kbId))
                .getOrDefault(kbId, kbRetrievalParams.defaults());
        double minRerank = kbP.minContextScore();
        double minFusion = kbP.minFusionScore();
        HitSelection sel = selectHits(new HitQuery(ro.reranked, ro.applied, topK, minRerank, minFusion,
                vectorScores, keywordScores));
        Map<String, Object> params = buildParams(kbP, kbId);
        List<String> warnings = buildWarnings(diag);
        return new KbProbeVo(
                query,
                sel.hits.isEmpty() ? "none" : "hit",
                sel.hits,
                merged.size(),
                ro.reranked.size(),
                sel.dropped,
                topK,
                System.currentTimeMillis() - t0,
                recallMs,
                ro.applied,
                ro.skip,
                Map.of("minRerank", minRerank, "minFusion", minFusion),
                params,
                warnings);
    }

    private Map<String, Double> collectVectorScores(String query, String kbId) {
        Map<String, Double> vectorScores = new HashMap<>();
        try {
            vectorScores.putAll(hybridRetrievalService.vectorScoreByKnowledge(query, List.of(kbId)));
        } catch (Exception e) {
            log.debug("[KB-PROBE] 取向量分量失败（不影响主结果）: {}", e.getMessage());
        }
        return vectorScores;
    }

    private Map<String, Double> collectKeywordScores(String query) {
        Map<String, Double> keywordScores = new HashMap<>();
        try {
            for (Knowledge k : hybridRetrievalService.keywordSearch(query)) {
                if (k.getId() != null){ keywordScores.put(String.valueOf(k.getId()), k.getKwScore()); }
            }
        } catch (Exception e) {
            log.debug("[KB-PROBE] 取关键词分量失败（不影响主结果）: {}", e.getMessage());
        }
        return keywordScores;
    }

    private RerankOutcome runRerank(String kbId, String query, List<HybridRetrievalService.Hit> merged,
                                    boolean wantRerank) {
        if (!wantRerank){ return new RerankOutcome(merged, false, null); }
        if (merged.size() < 2){ return new RerankOutcome(merged, false, "命中过少（<2），无需重排"); }
        AtomicReference<String> skipRef = new AtomicReference<>();
        try {
            List<HybridRetrievalService.Hit> reranked = kbRetrievalParams.withRerankModel(
                    List.of(kbId), Set.of(kbId), () -> rerankWithSkip(merged, query, skipRef));
            boolean applied = reranked.stream().anyMatch(h -> h.rerankScore() != null);
            return new RerankOutcome(reranked, applied, skipRef.get());
        } catch (Exception e) {
            return new RerankOutcome(merged, false, "重排失败：" + e.getMessage());
        }
    }

    private List<HybridRetrievalService.Hit> rerankWithSkip(List<HybridRetrievalService.Hit> merged,
                                                            String query, AtomicReference<String> skipRef) {
        List<HybridRetrievalService.Hit> r = rerankService.rank(merged, query);
        if (r.stream().anyMatch(h -> h.rerankScore() != null)){ return r; }
        // 未生效时取精确原因（须在覆盖作用域内取：此时路由=本库绑定的模型）
        String un = rerankService.debugUnavailableReason();
        skipRef.set(un != null ? un : "重排未生效（候选不足触发下限或服务不可用）");
        return r;
    }

    private record HitQuery(List<HybridRetrievalService.Hit> reranked, boolean rerankApplied, int topK,
                            double minRerank, double minFusion, Map<String, Double> vectorScores,
                            Map<String, Double> keywordScores) {
    }

    private HitSelection selectHits(HitQuery q) {
        List<HybridRetrievalService.Hit> reranked = q.reranked();
        boolean rerankApplied = q.rerankApplied();
        int topK = q.topK();
        double minRerank = q.minRerank();
        double minFusion = q.minFusion();
        Map<String, Double> vectorScores = q.vectorScores();
        Map<String, Double> keywordScores = q.keywordScores();
        List<Map<String, Object>> hits = new ArrayList<>();
        int dropped = 0;
        for (HybridRetrievalService.Hit h : reranked) {
            boolean hasRerank = h.rerankScore() != null;
            if (rerankApplied && !hasRerank) {
                dropped++;
                continue;
            }
            double rankScore = hasRerank ? h.rerankScore() : h.score();
            double gate = hasRerank ? minRerank : minFusion;
            if (gate > 0 && rankScore < gate) {
                dropped++;
                continue;
            }
            if (hits.size() >= topK){ continue; }
            hits.add(hitRow(h, vectorScores, keywordScores));
        }
        return new HitSelection(hits, dropped);
    }

    private Map<String, Object> hitRow(HybridRetrievalService.Hit h, Map<String, Double> vectorScores,
                                        Map<String, Double> keywordScores) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("knowledgeId", h.knowledgeId());
        row.put("docId", h.docId());
        row.put("docName", documentMetaCache.getFileName(h.docId()));
        row.put("title", h.title());
        row.put("titlePath", h.titlePath());
        row.put("chunkIndex", h.chunkIndex());
        row.put("score", round3(h.score()));
        row.put("rerankScore", h.rerankScore() == null ? null : round3(h.rerankScore()));
        row.put("vectorScore", vectorScores.get(h.knowledgeId()) == null
                ? null : round3(vectorScores.get(h.knowledgeId())));
        row.put("keywordScore", keywordScores.get(h.knowledgeId()) == null
                ? null : round3(keywordScores.get(h.knowledgeId())));
        row.put("snippet", snippet(h.content(), 240));
        return row;
    }

    private Map<String, Object> buildParams(KbRetrievalParamService.Params p, String kbId) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("vecThreshold", p.vecThreshold());
        params.put("vectorWeight", p.vectorWeight());
        params.put("keywordWeight", p.keywordWeight());
        params.put("rerankModel", p.rerankModel());
        params.put("rerankMinHits", p.rerankMinHits());
        params.put("rerankMaxHits", p.rerankMaxHits());
        params.put("vectorTopK", p.vectorTopK());
        params.put("keywordLimit", p.keywordLimit());
        params.put("minContextScore", p.minContextScore());
        params.put("minFusionScore", p.minFusionScore());
        params.put("lowConfidencePolicy", p.lowConfidencePolicy());
        params.put("top1Floor", p.top1Floor());
        KnowledgeBase kb = kbService.get(kbId);
        params.put("configured", kb != null && kb.getQueryParams() != null && !kb.getQueryParams().isBlank());
        return params;
    }

    private static List<String> buildWarnings(HybridRetrievalService.RetrievalDiag diag) {
        List<String> warnings = new ArrayList<>();
        if (diag.isVectorPartialFailed()){ warnings.add("向量检索部分失败，结果可能不完整"); }
        if (diag.isKeywordFailed()){ warnings.add("关键词检索失败，仅返回向量结果"); }
        if (diag.isKeywordFallback()){ warnings.add("关键词引擎降级为数据库匹配"); }
        if (diag.isKeywordBusy()){ warnings.add("关键词检索繁忙，本轮跳过关键词路"); }
        if (diag.aclPushdownError() != null){ warnings.add("库权限下推失败，已退回事后过滤"); }
        return warnings;
    }

    private static int clampInt(Object v, int def, int min, int max) {
        int n = def;
        if (v instanceof Number num){ n = num.intValue(); }
        else if (v != null) {
            try { n = Integer.parseInt(String.valueOf(v)); } catch (Exception e) {
                log.debug("[KbProbe] 数值解析失败按默认值 {} 处理: {}", def, v);
            }
        }
        return Math.max(min, Math.min(n, max));
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }

    private static String snippet(String content, int max) {
        if (content == null){ return ""; }
        String s = content.replaceAll("\\s+", " ").trim();
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }

    private static final class RerankOutcome {
        private final List<HybridRetrievalService.Hit> reranked;
        private final boolean applied;
        private final String skip;

        private RerankOutcome(List<HybridRetrievalService.Hit> reranked, boolean applied, String skip) {
            this.reranked = reranked;
            this.applied = applied;
            this.skip = skip;
        }
    }

    private static final class HitSelection {
        private final List<Map<String, Object>> hits;
        private final int dropped;

        private HitSelection(List<Map<String, Object>> hits, int dropped) {
            this.hits = hits;
            this.dropped = dropped;
        }
    }
}
