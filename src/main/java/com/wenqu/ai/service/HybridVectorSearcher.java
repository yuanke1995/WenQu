package com.wenqu.ai.service;

import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.util.RedisUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 混合检索的向量召回协作者：可见库收窄 → 文档级过滤下推 → 逐库 KNN（可补采一次）→ 合并排序。
 * 从 {@link HybridRetrievalService} 拆出，避免检索服务同时承载向量召回细节与融合逻辑。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class HybridVectorSearcher {

    private final KbVectorStoreRegistry kbVectorStores;
    private final RedisUtil redisUtil;
    private final KbRetrievalParamService kbRetrievalParams;
    private final RetrievalEligibilityService eligibility;

    /** 补采放大后的 topK 硬上限：防止「几乎全被剔除」时把 KNN 打成重负载 */
    private static final int MAX_TOPK_CAP = 60;

    /** 向量路文档范围下推的条数上限：超过它就不拼表达式，改由资格判定 + 补采（太长的 TAG IN 会拖垮 KNN） */
    private static final int DOC_FILTER_PUSHDOWN_MAX = 256;

    /** 带诊断的向量召回（严格按配置 topK 取一次，不补采） */
    public List<Document> vectorSearch(String query, HybridRetrievalService.RetrievalDiag diag,
                                       Collection<String> kbIds, RetrievalFilter filter) {
        return vectorSearch(query, diag, kbIds, 0, kbRetrievalParams.forScope(kbIds),
                filter == null ? RetrievalFilter.NONE : filter);
    }

    /** 带库级参数与补采目标的向量召回（主检索路径） */
    public List<Document> vectorSearch(String query, HybridRetrievalService.RetrievalDiag diag,
                                       Collection<String> kbIds, int minWantedHits,
                                       Map<String, KbRetrievalParamService.Params> params,
                                       RetrievalFilter filter) {
        VectorSpec s = new VectorSpec(query, diag, kbIds, minWantedHits, params, filter);
        return vectorSearch(s);
    }

    /**
     * 试检索用：按<b>知识块 id</b> 汇总原始向量分。
     * <p>必须与融合路同口径解析附加索引（QA 问法 / 父子子块）→ 来源块：直接拿 vector id 去对
     * {@code Hit.knowledgeId()} 会全部落空（附加索引的 id 不是块 id），前端就只能看到「向量 —」。
     */
    public Map<String, Double> vectorScoreByKnowledge(String query, Collection<String> kbIds) {
        List<Document> docs = vectorSearch(query, null, kbIds, RetrievalFilter.NONE);
        if (docs == null || docs.isEmpty()){ return Map.of(); }
        Map<String, Knowledge> kidMap = eligibility.loadKnowledgeBatch(docs);
        Map<String, Double> out = new HashMap<>();
        for (Document d : docs) {
            if (d.getId() == null){ continue; }
            String rawId = String.valueOf(d.getId());
            Knowledge k = kidMap.get(rawId);
            String kid = (k != null && !rawId.equals(String.valueOf(k.getId()))) ? String.valueOf(k.getId()) : rawId;
            double score = d.getScore() == null ? 0d : d.getScore();
            out.merge(kid, score, Math::max);
        }
        return out;
    }

    /** 向量检索参数包：查询/诊断/库范围/补采目标/库级参数/过滤条件。 */
    private record VectorSpec(String query, HybridRetrievalService.RetrievalDiag diag, Collection<String> kbIds,
                              int minWantedHits, Map<String, KbRetrievalParamService.Params> params,
                              RetrievalFilter filter) {
    }

    private List<Document> vectorSearch(VectorSpec s) {
        String query = s.query();
        HybridRetrievalService.RetrievalDiag diag = s.diag();
        Collection<String> kbIds = s.kbIds();
        int minWantedHits = s.minWantedHits();
        Map<String, KbRetrievalParamService.Params> params = s.params();
        RetrievalFilter filter = s.filter();
        RetrievalFilter f = filter == null ? RetrievalFilter.NONE : filter;
        if (isExplicitlyEmpty(f.kbIds()) || isExplicitlyEmpty(f.docIds())){ return List.of(); }
        // 全量重嵌入期间（任一实例执行 DROP/重建索引中）：向量索引不存在或半成品，
        // 直接跳过向量路（安静降级关键词路），避免对半成品索引检索产生错误/空召回与噪音告警
        if (reembedInProgress()) {
            log.debug("[RAG] 全量重嵌入进行中，向量路本次跳过（关键词路继续）");
            return List.of();
        }
        // 逐库：kbId → 该库的向量库实例（索引按库隔离，阈值也按库取）
        Map<String, VectorStore> stores = resolveVectorStores(kbIds);
        if (stores.isEmpty()){ return List.of(); }
        // 文档级过滤的精确下推：条件够严（命中文档 ≤ 上限）时把 docId IN (...) 拼进 KNN 过滤，
        // 避免「先取 topK 再过滤」把配额削薄；命中太多则不下推，交给资格判定 + 补采（见 resolvePushdownDocIds）。
        Set<String> pushdownDocIds = resolvePushdownDocIds(f, diag);
        if (pushdownDocIds != null && pushdownDocIds.isEmpty()){ return List.of(); }
        // 可见范围 + 文档范围过滤条件下推（检索时过滤）：必须在 similaritySearch 之前求值。
        String aclFilter = eligibility.buildAclFilter(kbIds, pushdownDocIds, diag);
        try {
            return searchWithSupplement(stores, query, aclFilter, f, minWantedHits, diag, params);
        } catch (Exception e) {
            // fail-loud：向量路失败不再静默空
            if (diag != null){ diag.vectorFailed(e.getMessage()); }
            log.warn("[FAIL-LOUD] 向量检索失败: {}", e.getMessage());
            return List.of();
        }
    }

    /** 初召回 + 权限有效召回补采（最多一次） */
    private List<Document> searchWithSupplement(Map<String, VectorStore> stores, String query, String aclFilter,
                                               RetrievalFilter f, int minWantedHits,
                                               HybridRetrievalService.RetrievalDiag diag,
                                               Map<String, KbRetrievalParamService.Params> params) {
        // 初召回各库用各自的库级 topK；补采放大基准取参与库最大值（见 roundVectorTopK）
        int baseTopK = roundVectorTopK(params);
        List<Document> first = similaritySearchAcross(
                new AcrossSpec(stores, query, aclFilter, 0, diag, params));
        if (minWantedHits <= 0 || first.isEmpty()){ return first; }

        int visibleCount = eligibility.countVisibleHits(first, f);
        if (visibleCount >= minWantedHits || visibleCount == 0){ return first; }

        // 保留率 = 有效/召回。visibleCount==0 已在上行 return，故除数必 >0
        double keepRate = (double) visibleCount / first.size();
        int target = Math.min((int) Math.ceil(baseTopK / keepRate), MAX_TOPK_CAP);
        if (target <= baseTopK) {
            log.debug("[RAG] 权限补采：放大后 topK={} 未超过 {} 上限，保持初召回（keepRate={}）",
                    target, MAX_TOPK_CAP, String.format("%.2f", keepRate));
            return first;
        }
        log.info("[RAG] 权限补采：有效命中 {}/{}（keepRate={}），topK {} → {} 补采一次",
                visibleCount, first.size(), String.format("%.2f", keepRate), baseTopK, target);
        List<Document> second = similaritySearchAcross(
                new AcrossSpec(stores, query, aclFilter, target, diag, params));
        return second.isEmpty() ? first : second;
    }

    private boolean reembedInProgress() {
        try {
            return Boolean.TRUE.equals(redisUtil.hasKey(DocumentService.REEMBED_LOCK_KEY));
        } catch (Exception e) {
            return false; // Redis 异常按未锁定处理（向量检索自身仍有 try-catch 兜底）
        }
    }

    /** null=不限；空集=明确「无结果」（不能当不限处理） */
    private static boolean isExplicitlyEmpty(Set<String> s) {
        return s != null && s.isEmpty();
    }

    /** 本轮向量召回基准（补采放大基准）：各库库级 topK 取最大；范围无库时走内置默认 */
    private static int roundVectorTopK(Map<String, KbRetrievalParamService.Params> params) {
        return params.values().stream().mapToInt(KbRetrievalParamService.Params::vectorTopK)
                .max().orElse(ConfigDefaults.RETRIEVAL_VECTOR_TOP_K);
    }

    /** 逐库检索参数包：各库向量库实例/查询/过滤/放大 topK/诊断/库级参数。 */
    private record AcrossSpec(Map<String, VectorStore> stores, String query, String aclFilter,
                              int topK, HybridRetrievalService.RetrievalDiag diag,
                              Map<String, KbRetrievalParamService.Params> params) {
    }

    private List<Document> similaritySearchAcross(AcrossSpec spec) {
        Map<String, VectorStore> stores = spec.stores();
        String query = spec.query();
        String aclFilter = spec.aclFilter();
        int topK = spec.topK();
        HybridRetrievalService.RetrievalDiag diag = spec.diag();
        Map<String, KbRetrievalParamService.Params> params = spec.params();
        KbRetrievalParamService.Params defaults = kbRetrievalParams.defaults();
        // 单库（绝大多数场景：范围命中单一库）直接查，保持原行为——异常上抛由 vectorSearch 记 vectorFailed
        if (stores.size() == 1) {
            Map.Entry<String, VectorStore> only = stores.entrySet().iterator().next();
            double vt = params.getOrDefault(only.getKey(), defaults).vecThreshold();
            int k = topK > 0 ? topK : params.getOrDefault(only.getKey(), defaults).vectorTopK();
            return only.getValue().similaritySearch(
                    buildVectorRequest(query, k, vt, aclFilter, diag));
        }
        // 多库：每库绑定的向量模型不同（向量空间互不相通），逐库检索后合并——同块保留最高分
        Map<String, Document> merged = new LinkedHashMap<>();
        for (Map.Entry<String, VectorStore> e : stores.entrySet()) {
            double vt = params.getOrDefault(e.getKey(), defaults).vecThreshold();
            int k = topK > 0 ? topK : params.getOrDefault(e.getKey(), defaults).vectorTopK();
            try {
                for (Document d : e.getValue().similaritySearch(
                        buildVectorRequest(query, k, vt, aclFilter, diag))) {
                    merged.merge(String.valueOf(d.getId()), d, (a, b) ->
                            parseScore(a.getScore()) >= parseScore(b.getScore()) ? a : b);
                }
            } catch (Exception ex) {
                // 多库检索中单库失败：其余库继续返回，但必须把失败透传到 diag——否则用户侧降级提示被吞、
                // 静默丢掉该库向量召回（单库整体失败走外层 vectorFailed，二者互斥）
                if (diag != null){ diag.vectorPartialFailed(ex.getMessage()); }
                log.warn("[FAIL-LOUD] 向量检索失败（多库检索中某库失败，其余库继续）: {}", ex.getMessage());
            }
        }
        List<Document> out = new ArrayList<>(merged.values());
        out.sort((a, b) -> Double.compare(parseScore(b.getScore()), parseScore(a.getScore())));
        return out;
    }

    /**
     * 构造单库的向量检索请求：topK 取全局配置、相似度阈值取<b>该库</b>的检索参数。
     * <p>下推失败（索引缺字段/表达式非法）时退回无过滤检索 + 事后过滤，绝不因下推失败中断检索。
     */
    private SearchRequest buildVectorRequest(String query, int topK, double vt,
            String aclFilter, HybridRetrievalService.RetrievalDiag diag) {
        SearchRequest.Builder builder = SearchRequest.builder()
                .query(query)
                // topK 直接取配置（默认 15，下限 1）：评估扫参需要小于 15 的值，max(15,...) 钳制会让扫参等价
                .topK(Math.max(1, topK))
                // 阈值以该库的 retrieval.vecThreshold 为准（0~1 钳制在解析层完成）；
                // 不设 yml 上限钳制——0.5+ 区间对扫参/精调是有效区间，钳制会让配置静默失效
                .similarityThreshold(vt);
        if (aclFilter != null && !aclFilter.isBlank()) {
            try {
                builder = builder.filterExpression(aclFilter);
            } catch (Exception e) {
                if (diag != null){ diag.aclPushdownFailed(e.getMessage()); }
                log.warn("[FAIL-LOUD] 库门过滤条件下推失败，本次退回无过滤向量检索（改由事后过滤兜底）: {}",
                        e.getMessage());
            }
        }
        return builder.build();
    }

    /**
     * 目标知识库集合 → 逐库的向量库实例（kbId → store；每库按各自绑定的向量模型路由独立索引）。
     * <p>返回 Map 而不是 List：阈值/权重按库取，调用方必须知道每个 store 属于哪个库。
     * <p>（去重语义仍保留：同一 store 实例只出现一次，键取该库 id。）
     *
     * <p><b>为什么必须在建实例之前按可见性收窄</b>：
     * 原来 kbIds 为空时直接 {@code allStores()} 展开<b>全部</b>已绑模型的库，不看当前用户能不能读。
     * 后果不是「多搜了点无关内容」这么轻——向量空间互不相通，逐库检索意味着<b>每个库都要用自己绑定的
     * 向量模型把 query 嵌一遍</b>，于是：
     * <ol>
     *   <li><b>烧别人的额度</b>：A 用户提问会去调 B 用户知识库绑定的供应商，B 的账户被扣费、
     * B 收到「额度不足」通知，而 A 全程不知情。</li>
     *   <li><b>报错归属错位</b>：库里那套「通知归属人不是管理员」的设计是对的（供应商谁建归谁），
     *       但检索期越权代打把这条设计的前提破坏了——owner 从没 configuring 过这条链路，却在替别人背额度；</li>
     *   <li><b>拖慢每一轮问答</b>：无谓的嵌入往返 + 无谓的索引 KNN。</li>
     * </ol>
     *
     * <p><b>与库门过滤的关系</b>：{@link #buildAclFilter} 编译的 kbId 表达式只对<b>已发出去的那次检索</b>生效，
     * 它挡得住「yuanke 的块被返回给 admin」，却<b>挡不住这次检索本身发生</b>（嵌入请求在过滤前就发出去了）。
     * 可见性必须在<b>发起检索之前</b>收窄，过滤只是第二道防线、不能顶替这一步。
     *
     * <p><b>安全方向</b>：可见库查询失败（{@code eligibility.loadVisibleKbIds()} 返回 null）时<b>不放行</b>——
     * 退化成「不搜任何库」，宁可本轮无召回也不越权代打他人额度（与库门表达式同一取向：
     * 空集=什么都搜得到是最危险的写法）。
     */
    private Map<String, VectorStore> resolveVectorStores(Collection<String> kbIds) {
        Set<String> visibleKbIds = eligibility.loadVisibleKbIds();
        if (visibleKbIds == null) {
            // 可见库判不出来 ⇒ 不猜、不放行：本轮不发起任何向量检索（fail-closed）
            log.error("[FAIL-LOUD] 可见库集合查询失败，本轮跳过向量检索（不代打无权库的向量模型）");
            return Map.of();
        }
        // 请求范围（智能体/工具绑定）更窄时取交集：范围外的库既无权也不该被检索
        Set<String> targetKbIds = new LinkedHashSet<>();
        for (com.wenqu.ai.model.KnowledgeBase kb : kbVectorStores.customKbs()) {
            if (!visibleKbIds.contains(kb.getId())){ continue; }
            if (kbIds != null && !kbIds.isEmpty() && !kbIds.contains(kb.getId())){ continue; }
            targetKbIds.add(kb.getId());
        }
        Map<String, VectorStore> out = new LinkedHashMap<>();
        for (String kbId : targetKbIds) {
            try {
                out.putIfAbsent(kbId, kbVectorStores.storeForKb(kbId));
            } catch (Exception e) {
                log.warn("[FAIL-LOUD] 知识库 {} 向量库构建失败（跳过该库）: {}", kbId, e.getMessage());
            }
        }
        return out;
    }

    private double parseScore(Double score) {
        return score == null ? 0 : score;
    }

    // ==================== 元数据下推 / 非生效文档过滤 ====================

    /**
     * 解析可精确下推的文档范围。
     *
     * <p>为什么分段：条件越严，命中文档越少——正好落在「≤上限精确下推」；条件越宽，命中文档越多，
     * topK 候选里绝大多数本来就符合条件，晚绑定过滤损失很小，补采再兜一层。这样不在索引里
     * 烘焙标签/类型等可运营字段，也避免把几千个 docId 拼进过滤表达式。
     *
     * @return null=不下推（无文档级条件或范围过大）；空集=确定无命中文档（调用方早退）
     */
    private Set<String> resolvePushdownDocIds(RetrievalFilter f, HybridRetrievalService.RetrievalDiag diag) {
        if (!f.hasDocConditions()) {
            if (diag != null){ diag.filterPushdown("none"); }
            return null;
        }
        Set<String> explicit = f.docIds();
        if (explicit != null) {
            if (explicit.size() > DOC_FILTER_PUSHDOWN_MAX) {
                if (diag != null){ diag.filterPushdown("large"); }
                return null;
            }
            if (diag != null){ diag.filterPushdown("exact"); }
            return explicit;
        }
        Set<String> ids = eligibility.queryEligibleDocIds(f, DOC_FILTER_PUSHDOWN_MAX + 1);
        if (ids == null) {
            if (diag != null){ diag.filterPushdown("none"); }
            return null;
        }
        if (ids.size() > DOC_FILTER_PUSHDOWN_MAX) {
            if (diag != null){ diag.filterPushdown("large"); }
            return null;
        }
        if (diag != null){ diag.filterPushdown("exact"); }
        return ids;
    }
}
