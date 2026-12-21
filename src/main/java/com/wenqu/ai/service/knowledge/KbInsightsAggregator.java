package com.wenqu.ai.service.knowledge;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.vo.document.DocumentHealthRowVo;
import com.wenqu.ai.vo.graph.GraphStatusVo;
import com.wenqu.ai.vo.kb.KbBriefVo;
import com.wenqu.ai.vo.kb.KbGraphStatVo;
import com.wenqu.ai.vo.kb.KbInsightsVo;
import com.wenqu.ai.vo.kb.KbOverviewRowVo;
import com.wenqu.ai.vo.kb.KbOverviewStatsVo;
import com.wenqu.ai.vo.kb.KbOverviewVo;
import com.wenqu.ai.vo.kb.KbRecentVo;
import com.wenqu.ai.vo.kb.KbRowVo;
import com.wenqu.ai.vo.kb.KbTopDocVo;
import com.wenqu.ai.service.knowledge.KbInsightsTrendAggregator.TrendData;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import com.wenqu.ai.service.document.DocumentService;
import com.wenqu.ai.service.document.DocumentStatsService;

/**
 * 知识库概览与单库洞察的聚合装配：把文档健康分布、命中统计、趋势聚合与最近活动组装成 VO。
 * 从 {@link KbInsightsService} 拆出，使洞察聚合与可读性校验/外部入口分离。
 */
@Component
@RequiredArgsConstructor
public class KbInsightsAggregator {

    private final DocumentService documentService;
    private final GraphRagService graphRagService;
    private final AiDocumentMapper documentMapper;
    private final KbInsightsTrendAggregator trendAggregator;
    private final KbInsightsAgentSupport agentSupport;

    // ==================== 概览 ====================

    /**
     * 知识库列表 + 体检数据：文档状态分布、知识块、90 天命中、最近使用、绑定智能体数、图谱规模。
     * 一次 healthReport + 一次问答日志扫描，避免前端逐卡请求。
     */
    public KbOverviewVo overview(List<KbRowVo> kbs) {
        Map<String, Map<String, Object>> healthByKb = healthByKb();
        Map<String, Long> recycleByKb = documentService.recycleCountsByKb();
        Map<String, String> docKb = documentService.docKbMap();
        Map<String, DocumentStatsService.HitStat> hits = documentService.hitStatsByDoc();
        Map<String, Long> hitByKb = new HashMap<>();
        Map<String, LocalDateTime> lastByKb = new HashMap<>();
        hits.forEach((docId, st) -> {
            String kbId = docKb.get(docId);
            if (kbId == null || kbId.isBlank()){ return; }
            hitByKb.merge(kbId, st.count(), Long::sum);
            if (st.lastAt() != null){ lastByKb.merge(kbId, st.lastAt(), (a, b) -> a.isAfter(b) ? a : b); }
        });
        Map<String, Integer> agentRefs = agentSupport.agentRefsByKb(kbs);

        long totalDocs = 0, totalChunks = 0, totalHits = 0, needAttention = 0;
        List<KbOverviewRowVo> rows = new ArrayList<>();
        for (KbRowVo m : kbs) {
            String id = m.id();
            Map<String, Object> h = healthByKb.getOrDefault(id, Map.of());
            long active = lng(h.get("docActive"));
            long parsing = lng(h.get("docParsing"));
            long failed = lng(h.get("docFailed"));
            long deprecated = lng(h.get("docDeprecated"));
            long chunkTotal = lng(h.get("chunkTotal"));
            long docTotal = lng(h.get("docTotal"));
            long recycled = recycleByKb.getOrDefault(id, 0L);
            long hit90d = hitByKb.getOrDefault(id, 0L);
            boolean archived = m.archived() == 1;
            boolean noEmbedding = m.embeddingRef() == null || m.embeddingRef().isBlank();
            // 官方内置库空壳（尚未手动同步）：空库且未绑模型是预期状态，不算需关注
            boolean officialUnsynced = Integer.valueOf(1).equals(m.builtin()) && docTotal == 0;
            boolean needAttentionRow = !archived && !officialUnsynced && (failed > 0 || parsing > 0 || noEmbedding);
            KbGraphStatVo graph = graphStatOf(id, m.graphEnabled());
            rows.add(new KbOverviewRowVo(
                    m.id(), m.name(), m.description(), m.icon(), m.queryParams(), m.parseParams(),
                    m.embeddingRef(), m.embeddingDimensions(), m.graphEnabled(), m.graphModelRef(),
                    m.isDefault(), m.builtin(), m.archived(), m.createdBy(), m.createTime(), m.updateTime(),
                    m.docCount(), docTotal, active, parsing, failed, deprecated, chunkTotal, recycled,
                    hit90d, lastByKb.get(id), agentRefs.getOrDefault(id, 0), noEmbedding, needAttentionRow, graph));

            totalDocs += docTotal;
            totalChunks += chunkTotal;
            totalHits += hit90d;
            if (needAttentionRow){ needAttention++; }
        }

        return new KbOverviewVo(
                new KbOverviewStatsVo(kbs.size(), totalDocs, totalChunks, totalHits, needAttention),
                rows);
    }

    /** 概览行的图谱统计（未开启/查询失败一律 0 与 building=false）。 */
    private KbGraphStatVo graphStatOf(String kbId, Integer graphEnabled) {
        if (!Integer.valueOf(1).equals(graphEnabled)) {
            return new KbGraphStatVo(0L, 0L, false);
        }
        try {
            GraphStatusVo st = graphRagService.status(kbId);
            return new KbGraphStatVo(lng(st.entities()), lng(st.triples()), st.building());
        } catch (Exception e) {
            return new KbGraphStatVo(0L, 0L, false);
        }
    }

    // ==================== 库洞察 ====================

    /** 单库洞察：健康分布、近 N 天趋势、Top 命中文档、未命中问题、最近活动 */
    public KbInsightsVo insights(KnowledgeBase kb, int d) {
        String kbId = kb.getId();
        LocalDateTime cutoff = LocalDateTime.now().minusDays(d);

        Map<String, Object> health = healthByKb().getOrDefault(kbId, Map.of());
        List<AiDocument> docs = docsOfKb(kb);
        Set<String> docIds = docs.stream().map(AiDocument::getId).filter(x -> x != null)
                .collect(Collectors.toSet());
        Map<String, String> docNames = docs.stream().filter(x -> x.getId() != null)
                .collect(Collectors.toMap(AiDocument::getId, x -> nvl(x.getFileName()), (a, b) -> a));

        TrendData td = trendAggregator.aggregate(kbId, d, cutoff, docIds);
        List<KbTopDocVo> topDocsLimited = topDocs(td.docHits(), docNames);
        List<KbRecentVo> recent = recentItems(kbId, docs);
        return new KbInsightsVo(KbBriefVo.of(kb), d, health, td.coverage(), td.trendRows(), topDocsLimited,
                td.unmatchedVos(), recent);
    }

    private List<KbTopDocVo> topDocs(Map<String, long[]> docHits, Map<String, String> docNames) {
        List<KbTopDocVo> topDocs = new ArrayList<>();
        docHits.forEach((docId, c) -> topDocs.add(new KbTopDocVo(docId, docNames.getOrDefault(docId, docId), c[0])));
        topDocs.sort((a, b) -> Long.compare(b.count(), a.count()));
        return topDocs.size() > 5 ? new ArrayList<>(topDocs.subList(0, 5)) : topDocs;
    }

    private List<KbRecentVo> recentItems(String kbId, List<AiDocument> docs) {
        List<AiDocument> recentDocs = new ArrayList<>(docs);
        recentDocs.sort(Comparator.comparing(AiDocument::getUpdateTime,
                Comparator.nullsLast(Comparator.reverseOrder())));
        List<KbRecentVo> recent = new ArrayList<>();
        for (int i = 0; i < Math.min(6, recentDocs.size()); i++) {
            AiDocument doc = recentDocs.get(i);
            recent.add(new KbRecentVo("doc", doc.getId(), doc.getFileName(), doc.getStatus(), doc.getUpdateTime()));
        }
        try {
            GraphStatusVo gs = graphRagService.status(kbId);
            if (gs.building()) {
                recent.add(0, new KbRecentVo("graph", null,
                        "知识图谱构建中 " + lng(gs.done()) + "/" + lng(gs.total()),
                        2, LocalDateTime.now()));
            }
        } catch (Exception ignored) {
        }
        return recent;
    }

    private Map<String, Map<String, Object>> healthByKb() {
        Map<String, Map<String, Object>> out = new HashMap<>();
        for (DocumentHealthRowVo row : documentService.healthReport().kbs()) {
            if (row.kbId() == null){ continue; }
            // 下游按 Map 键取数（docActive/docParsing/...）：这里保留 Map 形态，只把 VO 摊平回来
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("kbId", row.kbId());
            m.put("kbName", row.kbName());
            m.put("builtin", row.builtin());
            m.put("docTotal", row.docTotal());
            m.put("docActive", row.docActive());
            m.put("docDeprecated", row.docDeprecated());
            m.put("docParsing", row.docParsing());
            m.put("docFailed", row.docFailed());
            m.put("chunkTotal", row.chunkTotal());
            m.put("chunkNoVector", row.chunkNoVector());
            m.put("chunkRecycled", row.chunkRecycled());
            out.put(row.kbId(), m);
        }
        return out;
    }

    private List<AiDocument> docsOfKb(KnowledgeBase kb) {
        LambdaQueryWrapper<AiDocument> w = new LambdaQueryWrapper<AiDocument>().eq(AiDocument::getDeleted, 0);
        if (Integer.valueOf(1).equals(kb.getIsDefault())) {
            w.and(q -> q.eq(AiDocument::getKbId, kb.getId())
                    .or().isNull(AiDocument::getKbId)
                    .or().eq(AiDocument::getKbId, ""));
        } else {
            w.eq(AiDocument::getKbId, kb.getId());
        }
        return documentMapper.selectList(w.orderByDesc(AiDocument::getUpdateTime));
    }

    private static long lng(Object o) {
        return o instanceof Number n ? n.longValue() : 0L;
    }

    private static String nvl(String s) {
        return s == null ? "" : s;
    }
}
