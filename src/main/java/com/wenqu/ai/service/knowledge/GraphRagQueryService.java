package com.wenqu.ai.service.knowledge;

import com.wenqu.ai.common.BizException;
import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.config.ConfigKeys;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.GraphEntityMapper;
import com.wenqu.ai.mapper.GraphTripleMapper;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.GraphEntity;
import com.wenqu.ai.model.GraphTriple;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.vo.graph.GraphChunkVo;
import com.wenqu.ai.vo.graph.GraphEntityDetailVo;
import com.wenqu.ai.vo.graph.GraphEntityTripleVo;
import com.wenqu.ai.vo.graph.GraphEntityVo;
import com.wenqu.ai.vo.graph.GraphNeighborVo;
import com.wenqu.ai.vo.graph.GraphSearchHitVo;
import com.wenqu.ai.vo.graph.GraphTripleRowVo;
import com.wenqu.ai.vo.graph.GraphTriplesVo;
import com.wenqu.ai.vo.graph.GraphViewEdgeVo;
import com.wenqu.ai.vo.graph.GraphViewNodeVo;
import com.wenqu.ai.vo.graph.GraphViewTotalsVo;
import com.wenqu.ai.vo.graph.GraphViewVo;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import com.wenqu.ai.service.config.ConfigService;

/**
 * GraphRAG 只读查询协作者：三元组浏览、图谱视图、实体详情/邻域/搜索与源知识块读取。
 *
 * <p>从 {@link GraphRagService} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Component
public class GraphRagQueryService {

    private final GraphEntityMapper entityMapper;
    private final GraphTripleMapper tripleMapper;
    private final KnowledgeMapper knowledgeMapper;
    private final KnowledgeBaseMapper kbMapper;
    private final AiDocumentMapper docMapper;
    private final ConfigService configService;

    public GraphRagQueryService(GraphEntityMapper entityMapper, GraphTripleMapper tripleMapper,
                                KnowledgeMapper knowledgeMapper, KnowledgeBaseMapper kbMapper,
                                AiDocumentMapper docMapper, ConfigService configService) {
        this.entityMapper = entityMapper;
        this.tripleMapper = tripleMapper;
        this.knowledgeMapper = knowledgeMapper;
        this.kbMapper = kbMapper;
        this.docMapper = docMapper;
        this.configService = configService;
    }

    /** 三元组浏览（带实体名与溯源文档名，分页；图视图一次拉大批——size 上限放宽到 500） */
    public GraphTriplesVo triples(String kbId, int page, int size) {
        int p = Math.max(1, page);
        int s = Math.min(Math.max(10, size), 500);
        var pg = tripleMapper.selectPage(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(p, s),
                new LambdaQueryWrapper<GraphTriple>().eq(GraphTriple::getKbId, kbId)
                        .orderByDesc(GraphTriple::getCreateTime));
        // 实体名与文档名批量映射
        Set<String> entityIds = new HashSet<>();
        Set<String> docIds = new HashSet<>();
        for (GraphTriple t : pg.getRecords()) {
            entityIds.add(t.getSubjectId());
            entityIds.add(t.getObjectId());
            if (t.getDocId() != null){ docIds.add(t.getDocId()); }
        }
        Map<String, String> names = new HashMap<>();
        if (!entityIds.isEmpty()) {
            entityMapper.selectBatchIds(entityIds).forEach(e -> names.put(e.getId(), e.getName()));
        }
        Map<String, String> docNames = new HashMap<>();
        if (!docIds.isEmpty()) {
            docMapper.selectBatchIds(docIds).forEach(d -> docNames.put(d.getId(), d.getFileName()));
        }
        List<GraphTripleRowVo> rows = new ArrayList<>();
        for (GraphTriple t : pg.getRecords()) {
            rows.add(new GraphTripleRowVo(
                    t.getId(),
                    names.getOrDefault(t.getSubjectId(), t.getSubjectId()),
                    t.getPredicate(),
                    names.getOrDefault(t.getObjectId(), t.getObjectId()),
                    docNames.getOrDefault(t.getDocId(), t.getDocId()),
                    t.getChunkId()));
        }
        return new GraphTriplesVo(rows, pg.getTotal(), p, s);
    }

    // ==================== §5 图谱可视化：聚合查询（只读，RBAC 沿 /graph/** 门控） ====================

    /**
     * 图谱视图（§5 核心接口）：按关联度取前 {@code limit} 个实体 + 这些实体之间的关系
     * （同一 (主体,谓词,客体) 的多条三元组合并成一条带计数的关系边）。
     * <p>
     * 与 {@link #triples} 的分工：triples 是逐条核对清单（带来源文档名），view 是<b>画图数据</b>——
     * 度数在库内 GROUP BY 聚合，前端不用再拉全量三元组自行统计（大库下 500 条采样会以偏概全）。
     * 零三元组的孤立实体不进视图（画出来只是孤点，徒增噪音）；实体数超 limit 时 truncated=true，
     * 前端提示「展示关联度最高的前 N 个」，完整定位交给 {@link #search}（超出视图的实体聚焦其邻域）。
     */
    public GraphViewVo view(String kbId, int limit) {
        requireKb(kbId);
        int n = Math.min(Math.max(20, limit), 500);
        // 度数 = 实体在三元组中出现的次数（主语/客体两侧各记一次）
        Map<String, Integer> degree = new HashMap<>();
        tripleMapper.subjectDegree(kbId)
            .forEach(r -> degree.merge(str(r.get("entityId")), ((Number) r.get("cnt")).intValue(), Integer::sum));
        tripleMapper.objectDegree(kbId)
            .forEach(r -> degree.merge(str(r.get("entityId")), ((Number) r.get("cnt")).intValue(), Integer::sum));
        // 前 N 实体（按度数降序；同名次保持稳定序，避免刷新后布局无谓抖动）
        List<String> topIds = degree.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(n)
                .map(Map.Entry::getKey)
                .toList();
        List<GraphViewNodeVo> nodes = buildViewNodes(topIds, degree);
        List<GraphViewEdgeVo> edges = buildViewEdges(nodes, kbId);
        GraphViewTotalsVo totals = new GraphViewTotalsVo(
                entityMapper.selectCount(new LambdaQueryWrapper<GraphEntity>().eq(GraphEntity::getKbId, kbId)),
                tripleMapper.selectCount(new LambdaQueryWrapper<GraphTriple>().eq(GraphTriple::getKbId, kbId)));
        return new GraphViewVo(totals, n, degree.size() > nodes.size(), nodes, edges);
    }

    /** 图谱视图节点（按 topIds 顺序取实体行）。 */
    private List<GraphViewNodeVo> buildViewNodes(List<String> topIds, Map<String, Integer> degree) {
        List<GraphViewNodeVo> nodes = new ArrayList<>();
        if (!topIds.isEmpty()) {
            Map<String, GraphEntity> ents = entityMapper.selectBatchIds(topIds).stream()
                    .collect(Collectors.toMap(GraphEntity::getId, e -> e));
            for (String id : topIds) {
                GraphEntity e = ents.get(id);
                if (e == null){ continue; }// 三元组残留但实体行已被清（清图非事务边界）：跳过// 三元组残留但实体行已被清（清图非事务边界）：跳过
                nodes.add(new GraphViewNodeVo(
                        e.getId(),
                        e.getName(),
                        degree.get(id),
                        e.getMentionCount(),
                        e.getType() == null || e.getType().isBlank() ? "其他" : e.getType()));
            }
        }
        return nodes;
    }

    /** 图谱视图关系边（按节点 id 聚合）。 */
    private List<GraphViewEdgeVo> buildViewEdges(List<GraphViewNodeVo> nodes, String kbId) {
        List<GraphViewEdgeVo> edges = new ArrayList<>();
        if (!nodes.isEmpty()) {
            List<String> nodeIds = nodes.stream().map(GraphViewNodeVo::id).toList();
            for (Map<String, Object> r : tripleMapper.aggregateEdges(kbId, nodeIds)) {
                edges.add(new GraphViewEdgeVo(
                        str(r.get("sourceId")),
                        str(r.get("targetId")),
                        str(r.get("predicate")),
                        ((Number) r.get("cnt")).intValue()));
            }
        }
        return edges;
    }

    /**
     * 实体详情（§5 点实体看三元组）：实体的全部三元组（主/客两侧），带来源文档名与知识块定位
     * （chunkId/chunkIndex，前端「查看源块」用）。度数即三元组条数（与 view 的度数同口径）。
     */
    public GraphEntityDetailVo entityDetail(String kbId, String entityId) {
        requireKb(kbId);
        GraphEntity e = requireEntity(kbId, entityId);
        List<GraphTriple> ts = tripleMapper.selectList(new LambdaQueryWrapper<GraphTriple>()
                .eq(GraphTriple::getKbId, kbId)
                .and(w -> w.eq(GraphTriple::getSubjectId, entityId).or().eq(GraphTriple::getObjectId, entityId))
                .orderByDesc(GraphTriple::getCreateTime));
        Map<String, String> names = entityNames(ts);
        Map<String, String> docNames = docNames(ts);
        Map<String, Knowledge> chunks = chunksOf(ts);
        List<Map<String, Object>> rows = tripleRows(ts, entityId, names, docNames, chunks);
        String entityType = e.getType() == null || e.getType().isBlank() ? "其他" : e.getType();
        // 两种聚合视图（右栏「按关系类型」「按来源文档」）：前端只做展示，分组口径由服务端定，
        // 免得两处各写一套「空谓词归其他」「空来源归未标注」的规则而慢慢漂移。
        return new GraphEntityDetailVo(
                new GraphEntityVo(e.getId(), e.getName(), entityType, parseAliases(e),
                        e.getMentionCount() == null ? 0 : e.getMentionCount()),
                ts.size(),
                rows.stream().map(r -> new GraphEntityTripleVo(
                        str(r.get("id")),
                        str(r.get("subjectId")),
                        str(r.get("subject")),
                        str(r.get("predicate")),
                        str(r.get("objectId")),
                        str(r.get("object")),
                        str(r.get("otherId")),
                        str(r.get("other")),
                        r.get("doc") == null ? null : String.valueOf(r.get("doc")),
                        r.get("docId") == null ? null : String.valueOf(r.get("docId")),
                        r.get("chunkId") == null ? null : String.valueOf(r.get("chunkId")),
                        r.get("chunkIndex") instanceof Number n ? n.intValue() : null)).toList(),
                GraphTripleGrouper.byPredicate(rows),
                GraphTripleGrouper.byDoc(rows));
    }

    /** 实体行 id → 名称映射。 */
    private Map<String, String> entityNames(List<GraphTriple> ts) {
        Set<String> otherIds = new HashSet<>();
        for (GraphTriple t : ts) {
            otherIds.add(t.getSubjectId());
            otherIds.add(t.getObjectId());
        }
        Map<String, String> names = new HashMap<>();
        if (!otherIds.isEmpty()) {
            entityMapper.selectBatchIds(otherIds).forEach(x -> names.put(x.getId(), x.getName()));
        }
        return names;
    }

    /** 文档行 id → 文件名映射。 */
    private Map<String, String> docNames(List<GraphTriple> ts) {
        Set<String> docIds = new HashSet<>();
        for (GraphTriple t : ts) {
            if (t.getDocId() != null){ docIds.add(t.getDocId()); }
        }
        Map<String, String> docNames = new HashMap<>();
        if (!docIds.isEmpty()) {
            docMapper.selectBatchIds(docIds).forEach(d -> docNames.put(d.getId(), d.getFileName()));
        }
        return docNames;
    }

    /** 知识块 id → 知识块映射。 */
    private Map<String, Knowledge> chunksOf(List<GraphTriple> ts) {
        Set<String> chunkIds = new HashSet<>();
        for (GraphTriple t : ts) {
            if (t.getChunkId() != null){ chunkIds.add(t.getChunkId()); }
        }
        return chunkIds.isEmpty() ? Map.of()
                : knowledgeMapper.selectBatchIds(chunkIds).stream().collect(Collectors.toMap(Knowledge::getId, k -> k));
    }

    /** 三元组行 → 展示用 Map（含对端实体与源块定位）。 */
    private static List<Map<String, Object>> tripleRows(List<GraphTriple> ts, String entityId,
                                                        Map<String, String> names, Map<String, String> docNames,
                                                        Map<String, Knowledge> chunks) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (GraphTriple t : ts) {
            Knowledge k = t.getChunkId() == null ? null : chunks.get(t.getChunkId());
            boolean isSubject = entityId.equals(t.getSubjectId());
            String otherId = isSubject ? t.getObjectId() : t.getSubjectId();
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", t.getId());
            r.put("subjectId", t.getSubjectId());
            r.put("subject", names.getOrDefault(t.getSubjectId(), t.getSubjectId()));
            r.put("predicate", t.getPredicate());
            r.put("objectId", t.getObjectId());
            r.put("object", names.getOrDefault(t.getObjectId(), t.getObjectId()));
            // 关系对端：当前实体在主语位取宾语、反之取主语。聚合视图直接用它，前端不必再判方向。
            r.put("otherId", otherId);
            r.put("other", names.getOrDefault(otherId, otherId));
            r.put("doc", docNames.getOrDefault(t.getDocId(), t.getDocId()));
            r.put("docId", t.getDocId());
            r.put("chunkId", t.getChunkId());
            r.put("chunkIndex", k == null ? null : k.getChunkIndex());
            rows.add(r);
        }
        return rows;
    }

    /**
     * 实体邻域（§5 搜索定位的兜底）：搜索命中的实体不在默认视图前 N 里时，以它为中心取
     * 一跳邻域子图（该实体的全部三元组聚合），前端整体重渲染为聚焦视图——
     * 与 view() 的 nodes/edges 同构，渲染层零分叉。
     */
    public GraphNeighborVo neighbor(String kbId, String entityId) {
        GraphEntityDetailVo detail = entityDetail(kbId, entityId);
        List<GraphEntityTripleVo> ts = detail.triples();
        Map<String, Integer> degree = new LinkedHashMap<>();
        Map<String, Map<String, Object>> edgeByKey = buildEdgeMap(ts, degree);
        Map<String, String> names = neighborNames(detail, ts, entityId);
        Map<String, String> types = entityTypes(degree);
        List<GraphViewNodeVo> nodes = new ArrayList<>();
        for (Map.Entry<String, Integer> en : degree.entrySet()) {
            nodes.add(new GraphViewNodeVo(en.getKey(), names.getOrDefault(en.getKey(), en.getKey()),
                    en.getValue(), null, types.getOrDefault(en.getKey(), "其他")));
        }
        // 中心节点排最前（渲染层可据此给中心实体做视觉强调）
        nodes.sort((a, b) -> entityId.equals(a.id()) ? -1 : entityId.equals(b.id()) ? 1 : 0);
        List<GraphViewEdgeVo> edges = edgeByKey.values().stream()
                .map(m -> new GraphViewEdgeVo(str(m.get("source")), str(m.get("target")),
                        str(m.get("predicate")), ((Number) m.get("count")).intValue()))
                .toList();
        return new GraphNeighborVo(
                new GraphViewNodeVo(entityId, names.getOrDefault(entityId, entityId), null, null,
                        types.getOrDefault(entityId, "其他")),
                nodes,
                edges);
    }

    /** 邻域度数统计与聚合边映射。 */
    private static Map<String, Map<String, Object>> buildEdgeMap(List<GraphEntityTripleVo> ts,
                                                                 Map<String, Integer> degree) {
        // 聚合键 (subject,predicate,object) → 边；display 名映射已由 detail 做好（键用实体 id，显示时再换名）
        Map<String, Map<String, Object>> edgeByKey = new LinkedHashMap<>();
        for (GraphEntityTripleVo t : ts) {
            String s = t.subjectId();
            String o = t.objectId();
            degree.merge(s, 1, Integer::sum);
            degree.merge(o, 1, Integer::sum);
            String key = s + "|" + t.predicate() + "|" + o;
            edgeByKey.computeIfAbsent(key, k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("source", s);
                m.put("target", o);
                m.put("predicate", t.predicate());
                m.put("count", 0);
                return m;
            }).merge("count", 1, (a, b) -> ((Number) a).intValue() + ((Number) b).intValue());
        }
        return edgeByKey;
    }

    /** 邻域节点显示名映射（中心实体取自 detail，其余取三元组两端）。 */
    private static Map<String, String> neighborNames(GraphEntityDetailVo detail,
                                                     List<GraphEntityTripleVo> ts, String centerId) {
        Map<String, String> names = new HashMap<>();
        names.put(centerId, detail.entity().name());
        for (GraphEntityTripleVo t : ts) {
            names.put(t.subjectId(), t.subject());
            names.put(t.objectId(), t.object());
        }
        return names;
    }

    /** 邻域节点类型映射（缺省归「其他」）。 */
    private Map<String, String> entityTypes(Map<String, Integer> degree) {
        Map<String, String> types = new HashMap<>();
        if (!degree.isEmpty()) {
            for (GraphEntity e : entityMapper.selectBatchIds(degree.keySet())) {
                types.put(e.getId(), e.getType() == null || e.getType().isBlank() ? "其他" : e.getType());
            }
        }
        return types;
    }

    /**
     * 实体搜索（§5 按实体搜索定位）：按显示名/归一名模糊匹配（别名不参与——归一名已覆盖
     * 大小写/全半角差异，别名只影响抽取去重）。命中前 20 个，按提及次数降序。
     */
    public List<GraphSearchHitVo> search(String kbId, String q) {
        requireKb(kbId);
        String query = q == null ? "" : q.trim();
        if (query.isEmpty()){ return List.of(); }
        List<GraphEntity> hits = entityMapper.selectList(new LambdaQueryWrapper<GraphEntity>()
                .eq(GraphEntity::getKbId, kbId)
                .and(w -> w.like(GraphEntity::getName, query).or().like(GraphEntity::getNameNorm, query))
                .orderByDesc(GraphEntity::getMentionCount)
                .last("LIMIT 20"));
        List<GraphSearchHitVo> out = new ArrayList<>();
        for (GraphEntity e : hits) {
            out.add(new GraphSearchHitVo(e.getId(), e.getName(),
                    e.getMentionCount() == null ? 0 : e.getMentionCount()));
        }
        return out;
    }

    /**
     * 知识块内容（§5 跳转源知识块）：按 chunkId 取块原文 + 所属文档，供实体三元组面板
     * 「查看源块」弹层展示——溯源闭环的最后一跳。跨库 chunkId 一律拒绝（不泄露他库内容）。
     */
    public GraphChunkVo chunk(String kbId, String chunkId) {
        requireKb(kbId);
        if (chunkId == null || chunkId.isBlank()){ throw new BizException(404, "知识块不存在"); }
        Knowledge k = knowledgeMapper.selectById(chunkId);
        if (k == null){ throw new BizException(404, "知识块不存在"); }
        AiDocument doc = k.getDocId() == null ? null : docMapper.selectById(k.getDocId());
        if (doc == null || !kbId.equals(doc.getKbId())){ throw new BizException(404, "知识块不存在"); }
        String content = k.getContent() == null ? "" : k.getContent();
        int max = Math.max(500, configService.getInt(ConfigKeys.GRAPHRAG_CHUNK_VIEW_MAX_CHARS, 4000));
        boolean truncated = content.length() > max;
        return new GraphChunkVo(
                k.getId(),
                doc.getId(),
                doc.getFileName(),
                k.getChunkIndex(),
                k.getTitle(),
                k.getTitlePath(),
                truncated ? content.substring(0, max) : content,
                truncated);
    }

    private void requireKb(String kbId) {
        if (kbMapper.selectById(kbId) == null){ throw new BizException(404, "知识库不存在"); }
    }

    private GraphEntity requireEntity(String kbId, String entityId) {
        GraphEntity e = entityId == null ? null : entityMapper.selectById(entityId);
        if (e == null || !kbId.equals(e.getKbId())){ throw new BizException(404, "实体不存在"); }
        return e;
    }

    /** 实体别名 JSON → 列表（解析失败/为空返回空列表；展示封顶 8 条，与写入上限一致） */
    private List<String> parseAliases(GraphEntity e) {
        try {
            if (e.getAliases() == null || e.getAliases().isBlank()){ return List.of(); }
            List<String> list = JSON.parseArray(e.getAliases(), String.class);
            return list == null ? List.of() : list.stream().limit(8).toList();
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }
}
