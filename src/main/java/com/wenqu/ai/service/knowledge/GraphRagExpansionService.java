package com.wenqu.ai.service.knowledge;

import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.mapper.GraphEntityMapper;
import com.wenqu.ai.mapper.GraphTripleMapper;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.GraphEntity;
import com.wenqu.ai.model.GraphTriple;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.model.KnowledgeBase;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import com.wenqu.ai.service.retrieval.RetrievalFilter;
import com.wenqu.ai.service.retrieval.HybridRetrievalService;

/**
 * GraphRAG 检索扩展协作者（一跳）：命中块内容匹配实体 → 取三元组 → 反查真实知识块以衰减分并入结果。
 *
 * <p>从 {@link GraphRagService} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Slf4j
@Component
public class GraphRagExpansionService {

    private final GraphEntityMapper entityMapper;
    private final GraphTripleMapper tripleMapper;
    private final KnowledgeBaseMapper kbMapper;
    private final KnowledgeMapper knowledgeMapper;
    private final GraphRagVisibility visibility;

    public GraphRagExpansionService(GraphEntityMapper entityMapper, GraphTripleMapper tripleMapper,
                                    KnowledgeBaseMapper kbMapper, KnowledgeMapper knowledgeMapper,
                                    GraphRagVisibility visibility) {
        this.entityMapper = entityMapper;
        this.tripleMapper = tripleMapper;
        this.kbMapper = kbMapper;
        this.knowledgeMapper = knowledgeMapper;
        this.visibility = visibility;
    }

    /**
     * 主检索收口处的图扩展：命中块内容匹配实体 → 一跳三元组 → 反查真实知识块并入（衰减分 ×0.9）。
     * 开关按 kbIds 里 graph_enabled=1 的库生效；没开或无命中原样返回。
     */
    public List<HybridRetrievalService.Hit> expand(List<HybridRetrievalService.Hit> hits,
                                                   Collection<String> kbIds,
                                                   HybridRetrievalService.RetrievalDiag diag) {
        return expand(hits, kbIds, diag, RetrievalFilter.NONE);
    }

    /**
     * 主检索收口处的图扩展：命中块内容匹配实体 → 一跳三元组 → 反查真实知识块并入（衰减分 ×0.9）。
     * <p>扩展块与主检索命中同一份 {@link RetrievalFilter}：主路被标签/类型/时间筛掉的文档，
     * 不能从图路又塞回上下文与引用面板。
     */
    public List<HybridRetrievalService.Hit> expand(List<HybridRetrievalService.Hit> hits,
                                                   Collection<String> kbIds,
                                                   HybridRetrievalService.RetrievalDiag diag,
                                                   RetrievalFilter filter) {
        RetrievalFilter f = filter == null ? RetrievalFilter.NONE : filter;
        if (hits == null || hits.isEmpty()){ return hits; }
        ExpansionPlan plan = prepare(kbIds);
        if (plan == null){ return hits; }
        // 命中块内容匹配实体（取分数最高的前 8 个命中块做触发源）
        Map<String, Double> triggerEntityScore = collectTriggerScores(hits, plan.scope());
        if (triggerEntityScore.isEmpty()){ return hits; }
        return expandWithPlan(hits, plan, triggerEntityScore, diag, f);
    }

    /** 扩展准备：开启图谱的库 ∩ 检索范围 ∩ 可见库，并解析扩展上限；不满足扩展条件返回 null。 */
    private ExpansionPlan prepare(Collection<String> kbIds) {
        // 开启了 GraphRAG 的库（与本次检索范围求交）
        List<KnowledgeBase> graphKbs = kbMapper.selectList(new LambdaQueryWrapper<KnowledgeBase>()
                .eq(KnowledgeBase::getGraphEnabled, 1));
        if (graphKbs.isEmpty()){ return null; }
        Set<String> scope = resolveScope(graphKbs, kbIds);
        if (scope == null || scope.isEmpty()){ return null; }
        // 库级图扩展上限（全局槽位已退役 2026-11-14）：多库轮取参与库最大值，与召回量两键同口径；
        // 未配/非法值回落内置默认，显式 0=不扩展
        int expandTopK = resolveExpandTopK(graphKbs, scope);
        if (expandTopK == 0){ return null; }
        return new ExpansionPlan(scope, expandTopK);
    }

    /** 触发实体已确定：取一跳三元组、筛选候选块并并入结果。 */
    private List<HybridRetrievalService.Hit> expandWithPlan(List<HybridRetrievalService.Hit> hits,
                                                            ExpansionPlan plan,
                                                            Map<String, Double> triggerEntityScore,
                                                            HybridRetrievalService.RetrievalDiag diag,
                                                            RetrievalFilter f) {
        Set<String> existingKIds = hits.stream().map(HybridRetrievalService.Hit::knowledgeId)
                .filter(id -> id != null && !id.isBlank()).collect(Collectors.toSet());
        // 一跳三元组
        List<GraphTriple> triples = selectTriples(plan.scope(), triggerEntityScore.keySet());
        if (triples.isEmpty()){ return hits; }
        // 三元组 → 源块（真实块），按「两端实体触发分最高值 × 0.9」衰减，去重、封顶
        List<GraphTriple> picked = pickTriples(triples, triggerEntityScore, plan.expandTopK());
        Map<String, HybridRetrievalService.Hit> added =
                buildExpandedHits(picked, existingKIds, triggerEntityScore, plan, f);
        if (added.isEmpty()){ return hits; }
        return mergeExpanded(hits, added, triggerEntityScore, diag);
    }

    /** 统计扩展并并入并按分排序。 */
    private static List<HybridRetrievalService.Hit> mergeExpanded(List<HybridRetrievalService.Hit> hits,
                                                                  Map<String, HybridRetrievalService.Hit> added,
                                                                  Map<String, Double> triggerEntityScore,
                                                                  HybridRetrievalService.RetrievalDiag diag) {
        if (diag != null){ diag.addGraphExpanded(added.size()); }
        List<HybridRetrievalService.Hit> out = new ArrayList<>(hits);
        out.addAll(added.values());
        out.sort((a, b) -> Double.compare(b.score(), a.score()));
        log.debug("[GRAPH] 图扩展并入 {} 块（命中触发实体 {} 个）", added.size(), triggerEntityScore.size());
        return out;
    }

    /** 扩展准备结果：参与库范围与单库最大扩展上限。 */
    private record ExpansionPlan(Set<String> scope, int expandTopK) {}

    /** 本次扩展的库范围：graph_enabled 库 ∩ kbIds ∩ 当前身份可见库；不可见判定失败返回 null。 */
    private Set<String> resolveScope(List<KnowledgeBase> graphKbs, Collection<String> kbIds) {
        Set<String> scope = graphKbs.stream().map(KnowledgeBase::getId).collect(Collectors.toSet());
        if (kbIds != null && !kbIds.isEmpty()) {
            scope.retainAll(kbIds);
        }
        // 库级权限收口：graph_enabled 只说明「哪些库开了图谱」，不说明这一轮的用户看得见它们。
        // 不与可见库求交的话，kbIds 为空（非围墙轮）时 scope 就是全平台开了图谱的库——别人的
        // 私有库会经三元组扩进本轮上下文。判定与主检索同一来源（ResourceVisibilityService）；
        // 查不了就放弃本轮扩展（fail-closed，宁少扩不越权），无请求身份的线程按 SYSTEM 判定同口径。
        Set<String> visibleKbIds = visibility.visibleKbIdsOf();
        if (visibleKbIds == null){ return null; }
        scope.retainAll(visibleKbIds);
        return scope;
    }

    /** 参与库单库图扩展上限的最大值（缺省/非法回落默认）。 */
    private static int resolveExpandTopK(List<KnowledgeBase> graphKbs, Set<String> scope) {
        return graphKbs.stream().filter(kb -> scope.contains(kb.getId()))
                .mapToInt(GraphRagExpansionService::expandTopKOf)
                .max()
                .orElse(ConfigDefaults.GRAPH_EXPAND_TOP_K);
    }

    private static int expandTopKOf(KnowledgeBase kb) {
        String v = KbParamCodec.parse(kb.getQueryParams()).get(KbParamCodec.GRAPH_EXPAND_TOP_K);
        if (v == null){ return ConfigDefaults.GRAPH_EXPAND_TOP_K; }
        try {
            return Math.max(0, Integer.parseInt(v));
        } catch (NumberFormatException e) {
            return ConfigDefaults.GRAPH_EXPAND_TOP_K;
        }
    }

    /** 命中块内容匹配实体：每块最多触发 3 个实体，分数取该块触发分。 */
    private Map<String, Double> collectTriggerScores(List<HybridRetrievalService.Hit> hits, Set<String> scope) {
        Map<String, Double> triggerEntityScore = new HashMap<>();
        for (HybridRetrievalService.Hit hit : hits.stream()
                .sorted(Comparator.comparingDouble(HybridRetrievalService.Hit::score).reversed())
                .limit(8).toList()) {
            String content = hit.content() == null ? "" : hit.content();
            String title = hit.title() == null ? "" : hit.title();
            double score = hit.rerankScore() != null ? hit.rerankScore() : hit.score();
            List<GraphEntity> candidates = entityMapper.selectList(new LambdaQueryWrapper<GraphEntity>()
                    .in(GraphEntity::getKbId, scope)
                    .orderByDesc(GraphEntity::getMentionCount)
                    .last("LIMIT 300"));
            scoreMatchedEntities(candidates, content, title, score, triggerEntityScore);
        }
        return triggerEntityScore;
    }

    /** 单命中块匹配实体并记录最高触发分。 */
    private static void scoreMatchedEntities(List<GraphEntity> candidates, String content, String title,
                                             double score, Map<String, Double> triggerEntityScore) {
        int matched = 0;
        for (GraphEntity e : candidates) {
            if (matched >= 3){ break; }// 每个命中块最多触发 3 个实体（防长文本海量匹配）// 每个命中块最多触发 3 个实体（防长文本海量匹配）
            if (e.getName() == null || e.getName().length() < 2){ continue; }
            if ((content.contains(e.getName()) || title.contains(e.getName()))
                    && score > triggerEntityScore.getOrDefault(e.getId(), 0.0)) {
                triggerEntityScore.put(e.getId(), score);
                matched++;
            }
        }
    }

    /** 一跳三元组：任一端属于触发实体。 */
    private List<GraphTriple> selectTriples(Set<String> scope, Set<String> entityIds) {
        return tripleMapper.selectList(new LambdaQueryWrapper<GraphTriple>()
                .in(GraphTriple::getKbId, scope)
                .and(qw -> qw.in(GraphTriple::getSubjectId, entityIds)
                        .or().in(GraphTriple::getObjectId, entityIds))
                .last("LIMIT 100"));
    }

    /** 按触发分降序取前 expandTopK*2 条三元组。 */
    private static List<GraphTriple> pickTriples(List<GraphTriple> triples,
                                                 Map<String, Double> triggerEntityScore, int expandTopK) {
        return triples.stream()
                .sorted((a, b) -> Double.compare(
                        triggerScore(b, triggerEntityScore), triggerScore(a, triggerEntityScore)))
                .limit(expandTopK * 2L)
                .toList();
    }

    private static double triggerScore(GraphTriple t, Map<String, Double> scores) {
        return Math.max(scores.getOrDefault(t.getSubjectId(), 0.0),
                scores.getOrDefault(t.getObjectId(), 0.0));
    }

    /** 三元组 → 归属真实知识块（按触发分 ×0.9 衰减、去重、封顶 expandTopK）。 */
    private Map<String, HybridRetrievalService.Hit> buildExpandedHits(
            List<GraphTriple> picked, Set<String> existingKIds, Map<String, Double> triggerEntityScore,
            ExpansionPlan plan, RetrievalFilter filter) {
        Set<String> scope = plan.scope();
        int expandTopK = plan.expandTopK();
        Map<String, HybridRetrievalService.Hit> added = new LinkedHashMap<>();
        // 文档级权限与生效态先批量判（与主检索的晚绑定过滤同源同口径），再进并入循环——
        // 扩展块最后进的是同一份上下文与引用面板，主检索那道「库可读 且 文档自身可读（未配置共享跟随库）」
        // 这里一道都不能少；查询失败按空集 fail-closed，无权/弃用文档的块绝不因一次 DB 抖动混进来。
        List<String> candidateChunkIds = picked.stream()
                .map(GraphTriple::getChunkId)
                .filter(id -> id != null && !existingKIds.contains(id))
                .distinct()
                .toList();
        Map<String, Knowledge> chunkById = candidateChunkIds.isEmpty()
                ? Map.of()
                : knowledgeMapper.selectBatchIds(candidateChunkIds).stream()
                        .collect(Collectors.toMap(Knowledge::getId, k -> k, (a, b) -> a));
        Map<String, String> allowedDocKb = visibility.allowedDocKbOf(chunkById.values(), filter);
        ExpansionContext ctx = new ExpansionContext(existingKIds, chunkById, allowedDocKb,
                triggerEntityScore, scope);
        for (GraphTriple t : picked) {
            if (added.size() >= expandTopK){ break; }
            addExpandedHit(added, t, ctx);
        }
        return added;
    }

    private record ExpansionContext(Set<String> existingKIds, Map<String, Knowledge> chunkById,
                                    Map<String, String> allowedDocKb, Map<String, Double> triggerEntityScore,
                                    Set<String> scope) {
    }

    /** 并入单条扩展命中块（不满足条件静默跳过）。 */
    private void addExpandedHit(Map<String, HybridRetrievalService.Hit> added, GraphTriple t,
                                ExpansionContext ctx) {
        Set<String> existingKIds = ctx.existingKIds();
        Map<String, Knowledge> chunkById = ctx.chunkById();
        Map<String, String> allowedDocKb = ctx.allowedDocKb();
        Map<String, Double> triggerEntityScore = ctx.triggerEntityScore();
        Set<String> scope = ctx.scope();
        if (t.getChunkId() == null
            || existingKIds.contains(t.getChunkId()) || added.containsKey(t.getChunkId())){ return; }
        Knowledge chunk = chunkById.get(t.getChunkId());
        if (!isEligibleTriple(t, chunk, allowedDocKb, scope)){ return; }
        double origin = triggerScore(t, triggerEntityScore);
        if (origin <= 0){ return; }
        double score = origin * 0.9;
        List<String> images = parseImages(chunk);
        // 归属库回填：分域门/重排收敛/引用展示都按命中块 kbId 取参数，缺失会被当成“无库归属”回落内置默认。
        // 以文档当前所属库为准（文档移动后图谱数据随迁，但文档行才是归属真源）；取不到再退三元组所属库。
        String chunkKbId = resolveChunkKbId(t, chunk, allowedDocKb);
        added.put(chunk.getId(), new HybridRetrievalService.Hit(
                chunk.getId(), chunk.getDocId(), chunk.getTitle(), chunk.getContent(), images,
                score, chunk.getChunkIndex(), chunk.getTitlePath(), null, chunkKbId));
    }

    /** 扩展候选块是否可并入：生效态、库范围、文档级可见性。 */
    private static boolean isEligibleTriple(GraphTriple t, Knowledge chunk,
                                            Map<String, String> allowedDocKb, Set<String> scope) {
        if (chunk == null || (chunk.getStatus() != null && chunk.getStatus() == 1)){ return false; }
        if (t.getKbId() != null && !scope.contains(t.getKbId())){ return false; }
        String docId = chunk.getDocId() == null ? "" : String.valueOf(chunk.getDocId()).trim();
        if (!docId.isEmpty() && !allowedDocKb.containsKey(docId)){ return false; }
        return true;
    }

    /** 扩展块归属库：优先文档当前所属库，取不到回落三元组所属库。 */
    private static String resolveChunkKbId(GraphTriple t, Knowledge chunk, Map<String, String> allowedDocKb) {
        String docId = chunk.getDocId() == null ? "" : String.valueOf(chunk.getDocId()).trim();
        String chunkKbId = docId.isEmpty() ? null : allowedDocKb.get(docId);
        if (chunkKbId == null || chunkKbId.isBlank()){ chunkKbId = t.getKbId(); }
        return chunkKbId;
    }

    /** 知识块 images JSON → 字符串列表；解析失败/空返回空列表。 */
    private static List<String> parseImages(Knowledge chunk) {
        try {
            if (chunk.getImages() != null && !chunk.getImages().isBlank()) {
                return JSON.parseArray(chunk.getImages(), String.class);
            }
        } catch (Exception ignored) {
        }
        return List.of();
    }
}
