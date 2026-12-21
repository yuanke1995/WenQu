package com.wenqu.ai.service.retrieval;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Service;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.config.ConfigKeys;
import com.wenqu.ai.mapper.KnowledgeChildMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.mapper.KnowledgeQaMapper;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.document.DocumentAclTags;
import com.wenqu.ai.service.document.DocumentService;
import com.wenqu.ai.service.knowledge.GraphRagService;
import com.wenqu.ai.service.knowledge.KbParamCodec;
import com.wenqu.ai.service.knowledge.KbRetrievalParamService;
import com.wenqu.ai.service.knowledge.KbVectorStoreRegistry;
import com.wenqu.ai.service.knowledge.KeywordExtractor;
import com.wenqu.ai.service.knowledge.KeywordIndexService;
import com.wenqu.ai.service.knowledge.KeywordRecallService;
import com.wenqu.ai.service.knowledge.KnowledgeBaseService;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService;
import com.wenqu.ai.util.RedisUtil;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 混合检索：向量召回 + MySQL 关键词召回 并行执行 → 按 knowledgeId 合并去重 → 加权排序
 * <p>
 * 两路召回均只返回生效文档（status=0）的知识块：关键词路 SQL 过滤，向量路按命中块的 docId 批量剔除。
 * <p>
 * - 向量：topK <b>逐库</b>可调（retrieval.vectorTopK，多库轮补采基准取参与库最大值）
 *   + 逐库阈值（retrieval.vecThreshold），分数按该块所属库的阈值归一化到 0~1（(score-vt)/(1-vt)）
 * - 关键词：词元 LIKE 召回 + 词频加权（tf×idf，标题词频×2，归一化 0~1）
 * - 融合：向量分 × 向量权重 + 关键词分 × 关键词权重（加权和），双命中叠加各自分量；
 *   两路权重<b>逐库</b>取自知识库检索参数（见 {@link KbParamCodec}），留空继承全局（默认 0.6/0.4）
 * <p>
 * 阈值与权重按“块所属库”生效，而不是按回合压成一个标量：一轮可能跨多个库，各库语料分布不同，
 * 同一个阈值/权重不可能同时合适（法律库要关键词权重高、口语库要向量权重高）。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HybridRetrievalService {

    /** 全局默认（超时）：召回量两键已归库级（见 {@link KbParamCodec}），关键词路按轮取参与库最大值 */
    private long keywordTimeoutMs() { return configService.getInt(ConfigKeys.RETRIEVAL_KEYWORD_TIMEOUT_MS, 800); }

    private int keywordLimit() { return configService.getInt(KbParamCodec.KEYWORD_LIMIT,
        ConfigDefaults.RETRIEVAL_KEYWORD_LIMIT); }

    private final KbVectorStoreRegistry kbVectorStores;
    private final KnowledgeMapper knowledgeMapper;
    /** 附加索引命中解析：向量命中的 id 不是知识块 id 时，经 QA 问法表 / 子块表解析回来源块 */
    private final KnowledgeQaMapper knowledgeQaMapper;
    private final KnowledgeChildMapper knowledgeChildMapper;
    private final KeywordExtractor keywordExtractor;
    private final ConfigService configService;
    private final KeywordIndexService keywordIndexService;
    /** 关键词召回（Meili + MySQL 降级，独立协作者） */
    private final KeywordRecallService keywordRecall;
    private final RedisUtil redisUtil;
    private final ResourceVisibilityService resourceVisibilityService;
    /** 知识库共享范围：检索过滤要按"文档 + 所属库"两级判定（与管理接口同口径） */
    private final KnowledgeBaseService knowledgeBaseService;
    /** GraphRAG 图扩展（GraphRagService 不反向依赖本服务，无环） */
    private final GraphRagService graphRagService;
    /** ACL 标签编译：把可见库集合 + 当前身份编译成向量索引的 filter 表达式（检索时过滤） */
    private final DocumentAclTags documentAclTags;
    /** 库级检索参数（阈值/权重逐库生效；不依赖本服务，无环） */
    private final KbRetrievalParamService kbRetrievalParams;
    /** 资格判定与元数据过滤（可见性/元数据/非生效文档/正文载回；只读协作者） */
    private final RetrievalEligibilityService eligibility;

    /** 全量重嵌入进行中（持有分布式锁的实例正在 DROP/重建向量索引）→ 各实例向量路跳过降级关键词 */
    private boolean reembedInProgress() {
        try {
            return Boolean.TRUE.equals(redisUtil.hasKey(DocumentService.REEMBED_LOCK_KEY));
        } catch (Exception e) {
            return false; // Redis 异常按未锁定处理（向量检索自身仍有 try-catch 兜底）
        }
    }

    /**
     * 混合检索结果（titlePath 章节路径，检索侧拼装上下文用）。
     * rerankScore：重排模型相关度分（0~1，relevance_score），仅重排实际执行后由 RerankService 回填；
     * 未重排时为 null——score 始终是融合分（向量+关键词加权），两者口径不同，引用来源分别透出。
     * kbId：命中块所属库（向量 metadata 的库门字段；关键词路经 docId→kbId 映射补上）。
     * 库级阈值/权重按它取，重排模型也按“本轮命中库”收敛；联网/图扩展等合成命中可能为空。
     */
    public record Hit(String knowledgeId, String docId, String title, String content,
                      List<String> images, double score, Integer chunkIndex, String titlePath,
                      Double rerankScore, String kbId) {
        /** 回填重排分（其余字段原样拷贝；record 等值含大文本字段，重排排序直接用该分值比较） */
        public Hit withRerankScore(double rerankScore) {
            return new Hit(knowledgeId, docId, title, content, images, score, chunkIndex, titlePath,
                    rerankScore, kbId);
        }

        /** 回填融合分（融合是最后一步：两路分量先按块所属库的权重合成，再落到 Hit 上） */
        public Hit withScore(double score) {
            return new Hit(knowledgeId, docId, title, content, images, score, chunkIndex, titlePath,
                    rerankScore, kbId);
        }
    }

    /** 融合中间态：两路分量分开存，最后按块所属库的权重合成（权重逐库不同，不能先加权再合并） */
    private static final class FusedHit {
        private Hit hit;
        private String kbId;
        private double vec;
        private double kw;

        FusedHit(Hit hit, String kbId, double vec, double kw) {
            this.hit = hit;
            this.kbId = kbId;
            this.vec = vec;
            this.kw = kw;
        }
    }

    /**
     * 检索诊断（fail-loud：单路失败/降级标记，随检索结果透传给调用方上报 degradations）。
     * 只写不入日志，避免热路径日志噪音；由 ChatService 统一转成回答级警示。
     */
    public static final class RetrievalDiag {
        private boolean vectorFailed;
        /** 多库检索中某库失败（其余库仍正常返回）——与 vectorFailed 互斥：后者是单库向量路整体失败 */
        private boolean vectorPartialFailed;
        private boolean keywordFailed;   // Meili 不可用（探测失败/冷却/401）→ 本次降级 MySQL LIKE
        private boolean keywordBusy;     // 关键词降级检索繁忙/超时 → 本次跳过关键词路
        private boolean keywordFallback; // Meili 无命中回退 MySQL（仅调试面板展示，不扰用户）
        private boolean multiTimeout;    // 多路检索超时/失败 → 降级首路/仅用已完成结果
        private String lastError;
        private int graphExpanded;       // 图扩展并入的块数（GraphRAG 开启的库才有值）
        private String aclPushdownError; // ACL 过滤条件下推失败（已退回事后过滤兜底，非越权但召回受损）
        private final java.util.concurrent.atomic.AtomicInteger metaFiltered =
                new java.util.concurrent.atomic.AtomicInteger(); // 被元数据条件剔除的候选数（多路并行时累加）
        private String filterPushdown;   // exact=文档范围已下推 / large=过大未下推 / none=无文档级条件
        private String keywordEngine;    // meili / mysql / mysql(filter)
        private boolean rewriteApplied;  // 本轮追问改写是否成功
        private String rewrittenQuery;   // 改写后的检索词（未改写为 null）
        private String rewriteSkipReason;// 未改写原因（no-history/standalone/timeout/failed...）
        private long rewriteElapsedMs;   // 改写耗时
        private List<String> subQueries = List.of(); // 本轮原问题拆出的子问题（只诊断，不改变检索路径）

        void vectorFailed(String err) { this.vectorFailed = true;
        this.lastError = err;
        }

        void vectorPartialFailed(String err) { this.vectorPartialFailed = true;
        if (this.lastError == null){ this.lastError = err; }
        }

        void keywordFailed() { this.keywordFailed = true; }

        void keywordBusy() { this.keywordBusy = true; }

        void keywordFallback() { this.keywordFallback = true; }

        void multiTimeout() { this.multiTimeout = true; }

        /** 库门下推失败（记 error 而非布尔：既要让调试面板看到原因，也避免多字段互相覆盖）。字段名沿用 acl* 前缀，属既有 API 契约不更名 */
        void aclPushdownFailed(String err) { this.aclPushdownError = err; }

        void addMetaFiltered(int n) {
            if (n > 0) { this.metaFiltered.addAndGet(n); }
        }

        void filterPushdown(String mode) { this.filterPushdown = mode; }

        void keywordEngine(String engine) { this.keywordEngine = engine; }

        public void subQueries(List<String> qs) { this.subQueries = qs == null ? List.of() : List.copyOf(qs); }

        public void rewriteApplied(String query, long ms) {
            this.rewriteApplied = true;
            this.rewrittenQuery = query;
            this.rewriteSkipReason = null;
            this.rewriteElapsedMs = Math.max(0, ms);
        }

        public void rewriteSkipped(String reason, long ms) {
            this.rewriteApplied = false;
            this.rewrittenQuery = null;
            this.rewriteSkipReason = reason;
            this.rewriteElapsedMs = Math.max(0, ms);
        }

        /** 清空本次诊断（改写回退/二次检索前调用：最终用于回答的那次检索的状态为准） */
        void reset() {
            this.vectorFailed = false;
            this.vectorPartialFailed = false;
            this.keywordFailed = false;
            this.keywordBusy = false;
            this.keywordFallback = false;
            this.multiTimeout = false;
            this.lastError = null;
            this.aclPushdownError = null;
            this.metaFiltered.set(0);
            this.filterPushdown = null;
            this.keywordEngine = null;
            this.rewriteApplied = false;
            this.rewrittenQuery = null;
            this.rewriteSkipReason = null;
            this.rewriteElapsedMs = 0;
            this.subQueries = List.of();
        }

        public boolean isVectorFailed() { return vectorFailed; }

        public boolean isVectorPartialFailed() { return vectorPartialFailed; }

        public boolean isKeywordFailed() { return keywordFailed; }

        public boolean isKeywordBusy() { return keywordBusy; }

        public boolean isKeywordFallback() { return keywordFallback; }

        public boolean isMultiTimeout() { return multiTimeout; }

        public String lastError() { return lastError; }

        public int getGraphExpanded() { return graphExpanded; }

        public void addGraphExpanded(int n) { this.graphExpanded += n; }

        public int getMetaFiltered() { return metaFiltered.get(); }

        public String filterPushdown() { return filterPushdown; }

        public String keywordEngine() { return keywordEngine; }

        public boolean isRewriteApplied() { return rewriteApplied; }

        public String rewrittenQuery() { return rewrittenQuery; }

        public String rewriteSkipReason() { return rewriteSkipReason; }

        public long getRewriteElapsedMs() { return rewriteElapsedMs; }

        public List<String> subQueries() { return subQueries; }

        /** 改写是否属于异常降级（超时/失败）；no-history/standalone 等是正常跳过 */
        public boolean isRewriteFailed() {
            return "timeout".equals(rewriteSkipReason) || "failed".equals(rewriteSkipReason);
        }

        /** 库门下推失败原因（null=本次下推正常）。字段名沿用 acl* 前缀，属既有 API 契约不更名 */
        public String aclPushdownError() { return aclPushdownError; }
    }

    /**
     * 混合检索：返回按融合分降序的结果（已过滤弃用文档）。
     */
    public List<Hit> search(String query) {
        return search(query, null);
    }

    /** 带诊断的混合检索（fail-loud：单路失败/降级写入 diag，由调用方转回答级警示）；kbIds 限定检索的知识库（空=全部） */
    public List<Hit> search(String query, RetrievalDiag diag) {
        return search(query, diag, null);
    }

    /**
     * 混合检索；{@code kbIds} 限定检索的知识库（空=全部）。
     * <p><b>不启用权限补采</b>（{@code adaptiveTopK=false}），供量化评估
     * （{@code RetrievalEvaluationService}）与检索调试面板使用：它们比较的是检索策略本身，
     * 补采会改变 topK 语义、让跨轮基线不可比。
     */
    public List<Hit> search(String query, RetrievalDiag diag, java.util.Collection<String> kbIds) {
        return search(query, diag, kbIds, false);
    }

    /**
     * @param kbIds 限定检索的知识库（空=全部）
     * @param adaptiveTopK 是否启用「权限有效召回」补采（见 {@link #vectorSearch}）。
     *        <b>{@code false} 时严格按配置 topK 取一次</b>——量化评估与检索调试必须走此路。
     *        生产问答走 {@code true}，让权限过滤参与配额计算。
     */
    public List<Hit> search(String query, RetrievalDiag diag, java.util.Collection<String> kbIds,
            boolean adaptiveTopK) {
        return search(query, diag, kbIds, adaptiveTopK, RetrievalFilter.NONE);
    }

    /**
     * 混合检索（带元数据过滤）。
     *
     * <p><b>过滤为什么必须在召回内部</b>：标签/文档范围/类型/时间如果等召回完再剔，
     * {@code vectorTopK} 会先被无关文档占满，剔完只剩零星几条甚至为空，而系统以为召回正常。
     * 这里把条件并进「可见性资格判定」，让权限补采机制同时覆盖元数据削薄；
     * 关键词路再单独把条件下推进 SQL，保证 {@code LIMIT} 作用在过滤之后。
     *
     * <p><b>空集合语义</b>：{@code filter.kbIds}/{@code filter.docIds} 为空集表示「无结果」，
     * 直接早退，不发起 embedding 与 KNN。
     */
    public List<Hit> search(String query, RetrievalDiag diag, java.util.Collection<String> kbIds,
            boolean adaptiveTopK, RetrievalFilter filter) {
        RetrievalFilter rf = filter == null ? RetrievalFilter.NONE : filter;
        if (isExplicitlyEmpty(rf.kbIds()) || isExplicitlyEmpty(rf.docIds())) {
            if (diag != null){ diag.filterPushdown("none"); }
            return List.of();
        }
        // 本轮真正要搜的库：智能体库界 ∩ @ 知识库收窄（两者都空=不限；交集为空=无结果）
        java.util.Collection<String> scopeKbIds = effectiveKbScope(kbIds, rf.kbIds());
        if (scopeKbIds != null && scopeKbIds.isEmpty()) {
            if (diag != null){ diag.filterPushdown("none"); }
            return List.of();
        }
        // 库界必须同时作用于关键词路：关键词路本就不按向量库界走，只传 kbIds 给向量路会漏一半
        //（墙内助手/工作流节点/对外接口的命中会从关键词路越界进来）。并进 filter 后两条路同一份范围。
        RetrievalFilter ef = scopeKbIds == null ? rf : rf.withKbIds(new LinkedHashSet<>(scopeKbIds));
        // 本轮库级参数逐库解析一次：阈值/权重都按“命中块所属库”取，不能压成回合级标量。
        // 取值链见 KbRetrievalParamService：显式覆盖(评估扫参) > 库级 JSON > 全局设置。
        Map<String, KbRetrievalParamService.Params> params = kbRetrievalParams.forScope(scopeKbIds);
        KbRetrievalParamService.Params defaults = kbRetrievalParams.defaults();
        if (scopeKbIds != null && !scopeKbIds.isEmpty()) {
            params.keySet().retainAll(new LinkedHashSet<>(scopeKbIds));
        }

        // 可见范围过滤（资源共享范围）：当前用户不可见的文档在向量/关键词两路统一剔除
        // 1. 向量召回（放大召回率；按目标知识库的向量模型分组逐库检索后合并）
        //    adaptiveTopK=true 时按「权限有效召回目标」补采（生产问答）；false 时严格按库级 topK 一次（评估/调试）
        //    补采还受总闸约束（RETRIEVAL_ACL_TOPK_SUPPLANT，平台固定默认开）：补采顶掉尾部为平台固定行为（见下方 KNN 成本说明）
        boolean supplement = adaptiveTopK && ConfigDefaults.RETRIEVAL_ACL_TOPK_SUPPLANT;
        List<Document> vectorDocs = supplement
                ? vectorSearch(new VectorSpec(query, diag, scopeKbIds, roundVectorTopK(params), params, ef))
                : vectorSearch(new VectorSpec(query, diag, scopeKbIds, 0, params, ef));

        // 2. 关键词召回（并行，超时兜底）。库界已并进 filter（关键词路同样受约束），
        //    召回上限按轮取参与库最大值（单库轮即该库值；显式覆盖已在 Params 解析时折进各库值）
        int kwLimit = params.values().stream().mapToInt(KbRetrievalParamService.Params::keywordLimit)
                .max().orElse(ConfigDefaults.RETRIEVAL_KEYWORD_LIMIT);
        List<Knowledge> kwDocs = keywordSearch(query, diag, kwLimit, ef);

        // 3. 批量加载向量命中的知识块元数据（一次 selectBatchIds 替代逐条 selectById）+ 不可召回文档集合
        Map<String, Knowledge> kidMap = eligibility.loadKnowledgeBatch(vectorDocs);
        Set<String> blockedDocIds = eligibility.loadNonRetrievableDocIds(kidMap);

        // 4. 资格过滤（**晚绑定**：召回后才判，只查「本轮命中的那些文档」）
        //    若召回前全表扫 c_ai_document 算不可见集合，文档量涨上去就是每问一次全表，
        //    且 ACL 真相被复制进向量 metadata 造成两处口径（详见 DocumentAclTags 类注释）。
        //    这里只对命中块涉及的 docId 批量查一次（WHERE id IN (...)，主键索引、亚毫秒级），
        //    可见性收敛到 ResourceVisibilityService，元数据条件收敛到 RetrievalFilter，同一批文档行上判完。
        //    docKb 顺手带回 docId→kbId：关键词路只拿到 docId，没有它就无法按库取权重。
        Map<String, String> docKb = new HashMap<>();
        RetrievalEligibilityService.Eligibility eligible = eligibility.loadEligibleDocIdsOfHits(vectorDocs, kwDocs,
                kidMap, docKb, ef);
        Set<String> eligibleDocIds = eligible.docIds();
        boolean requiresDoc = ef.requiresDocument();
        if (diag != null){ diag.addMetaFiltered(eligible.metaRejected()); }

        // 5. 融合：先存两路归一化分量，最后按块所属库的权重合成
        //    向量命中：非生效文档（弃用/解析中/解析失败）跳过，与关键词路 status=0 语义一致
        //    附加索引命中（QA 问法/父子子块）：向量 id 不是知识块 id，kidMap 已解析回来源块——同一块可被块向量与
        //    多个附加向量同时命中，按 knowledgeId 合并保留最高向量分（与"双命中叠加"的关键词路互不干扰）
        Map<String, FusedHit> fused = new LinkedHashMap<>();
        for (Document doc : vectorDocs) {
            Knowledge k = kidMap.get(String.valueOf(doc.getId()));
            boolean augHit = k != null && !String.valueOf(doc.getId()).equals(String.valueOf(k.getId()));
            String kid = augHit ? String.valueOf(k.getId()) : String.valueOf(doc.getId());
            String docId = k != null
                && k.getDocId() != null ? String.valueOf(k.getDocId()) : RetrievalEligibilityService.metadataDocId(doc);
            if (docId != null && blockedDocIds.contains(docId)) {
                log.debug("[RAG] 跳过非生效文档命中: docId={} kid={}", docId, kid);
                continue;
            }
            // 资格判定：无文档行的手动块在有文档级条件时剔除（宁少不滥）；有文档行的按资格集合判
            if (docId == null || docId.isBlank()) {
                if (requiresDoc) {
                    if (diag != null){ diag.addMetaFiltered(1); }
                    log.debug("[RAG] 跳过无文档归属的手动块（本轮有文档级过滤）: kid={}", kid);
                    continue;
                }
            } else if (!eligibleDocIds.contains(docId)) {
                log.debug("[RAG] 跳过不可见/不符合过滤条件的文档命中: docId={} kid={}", docId, kid);
                continue;
            }
            if (k != null && k.getStatus() != null && k.getStatus() == 1) {
                log.debug("[RAG] 跳过已停用知识块: kid={}", kid);
                continue;
            }
            // 向量的库门字段是 @kbId；RedisVectorStore 可能丢 metadata，退 docId→kbId 映射
            String kbId = RetrievalHitFactory.metadataKbId(doc);
            if (kbId == null || kbId.isBlank()){ kbId = docId == null || docId.isBlank() ? null : docKb.get(docId); }
            double vt = params.getOrDefault(kbId, defaults).vecThreshold();
            double vecNorm = RetrievalHitFactory.normalizeScore(parseScore(doc.getScore()), vt);
            Hit hit = augHit ? RetrievalHitFactory.buildAugHit(doc, k, kid, 0,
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
        // 关键词命中：与向量命中叠加（两路分量相加）；词频加权分 0~1
        for (Knowledge k : kwDocs) {
            // 资格判定与向量路同口径（docId 为空的手动块在有文档级条件时剔除）
            String kDocId = k.getDocId() == null ? "" : String.valueOf(k.getDocId());
            if (kDocId.isBlank()) {
                if (requiresDoc) {
                    if (diag != null){ diag.addMetaFiltered(1); }
                    log.debug("[RAG] 跳过无文档归属的手动块（关键词路，本轮有文档级过滤）: kid={}", k.getId());
                    continue;
                }
            } else if (!eligibleDocIds.contains(kDocId)) {
                log.debug("[RAG] 跳过不可见/不符合过滤条件的文档命中（关键词路）: docId={} kid={}", kDocId, k.getId());
                continue;
            }
            String kbId = kDocId.isBlank() ? null : docKb.get(kDocId);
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

        List<Hit> result = new ArrayList<>(fused.size());
        for (FusedHit f : fused.values()) {
            KbRetrievalParamService.Params p = params.getOrDefault(f.kbId, defaults);
            // 单路为空时分数为绝对加权和——向量单飞=vectorWeight×vecNorm，关键词单飞=keywordWeight×hitRate，
            // 两者同体系可直接比较排序；权重逐库取自库设置，留空继承全局
            result.add(f.hit.withScore(p.vectorWeight() * f.vec + p.keywordWeight() * f.kw));
        }
        result.sort((a, b) -> Double.compare(b.score(), a.score()));
        // GraphRAG 图扩展：按库级开关一跳补块（真实块衰减分并入，diag.graphExpanded 计数）
        // 扩展块与主检索命中同一份过滤条件，避免「主路筛掉、图路又塞回来」。
        try {
            result = graphRagService.expand(result, scopeKbIds, diag, ef);
        } catch (Exception e) {
            log.warn("[RAG] 图扩展失败（不影响主检索结果）: {}", e.getMessage());
        }
        return result;
    }

    /** null=不限；空集=明确「无结果」（不能当不限处理） */
    private static boolean isExplicitlyEmpty(Set<String> s) {
        return s != null && s.isEmpty();
    }

    /**
     * 本轮真正要搜的库：库界（智能体墙）∩ 过滤条件里的库（@ 知识库收窄）。
     * 两者都为空 = 不限；交集为空 = 无结果（调用方早退）。
     */
    private static java.util.Collection<String> effectiveKbScope(java.util.Collection<String> wallKbIds,
                                                                 Set<String> filterKbIds) {
        boolean wallEmpty = wallKbIds == null || wallKbIds.isEmpty();
        if (wallEmpty){ return filterKbIds; }
        if (filterKbIds == null){ return wallKbIds; }
        Set<String> out = new LinkedHashSet<>(wallKbIds);
        out.retainAll(filterKbIds);
        return out;
    }

    /** 资格判定结果：通过「可见 + 元数据条件」的文档集合，以及被元数据条件单独剔除的条数（诊断用） */
    /**
     * 多路并行检索线程池（daemon，供深度思考多路检索用）。线程数随 chat.pipelineThreads 联动
     * （searchMulti 入口对齐）：深度思考每轮最多并行 maxSubQueries 路，固定 4 线程在百级并发下
     * 让多路检索退化成串行、整段撞 8s 总超时后只保留首路——多路召回名存实亡
     */
    private ThreadPoolExecutor multiSearchPool = new ThreadPoolExecutor(4, 4, 0L, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(), r -> {
        Thread t = new Thread(r, "multi-search");
        t.setDaemon(true);
        return t;
    });

    /** 与 chat.pipelineThreads 对齐（每次多路检索前校一次，int 比较开销可忽略）：单路检索是
     *  亚秒~秒级任务，给流水线同等并发即可让 N 路 × M 轮的任务波次摊平 */
    private void syncMultiSearchSize() {
        int n = Math.max(4, configService.getInt("chat.pipelineThreads", 32));
        if (n == multiSearchPool.getCorePoolSize()){ return; }
        multiSearchPool.setMaximumPoolSize(Math.max(multiSearchPool.getMaximumPoolSize(), n));
        multiSearchPool.setCorePoolSize(n);
        multiSearchPool.setMaximumPoolSize(n);
    }


    @jakarta.annotation.PreDestroy
    void shutdownMultiSearch() {
        multiSearchPool.shutdownNow();
    }

    /**
     * 多路并行检索（深度思考用）：多个 query 并行调用 search()，按 knowledgeId 合并去重，保留最高分
     * 单 query 直接委托 search()；并行总超时 8s（超时用已完成结果）
     */
    public List<Hit> searchMulti(List<String> queries) {
        return searchMulti(queries, null);
    }

    /** 带诊断的多路检索（fail-loud：超时/失败降级首路写入 diag） */
    public List<Hit> searchMulti(List<String> queries, RetrievalDiag diag) {
        return searchMulti(queries, diag, null);
    }

    public List<Hit> searchMulti(List<String> queries, RetrievalDiag diag, java.util.Collection<String> kbIds) {
        return searchMulti(queries, diag, kbIds, false);
    }

    /**
     * 多路检索；{@code adaptiveTopK} 见 {@link #search(String, RetrievalDiag, java.util.Collection, boolean)}。
     * <p><b>多路的补采按路数收敛</b>：≤2 路开（每路补 1 次、最坏 topK 翻倍，总 KNN 成本 ≤4 倍，
     * 且多路本就为拆子问题取多样性，收益最大）；≥3 路不开——N 路同步放大 KNN 而
     * {@code multiSearchPool} 线程有限（随 chat.pipelineThreads 联动，终归有上界），成本乘路数后超时风险陡增，此时归并后的多路共识与
     * 多样性收益已能覆盖名额损失。
     */
    public List<Hit> searchMulti(List<String> queries, RetrievalDiag diag,
            java.util.Collection<String> kbIds, boolean adaptiveTopK) {
        return searchMulti(queries, diag, kbIds, adaptiveTopK, RetrievalFilter.NONE);
    }

    /**
     * 多路检索（带元数据过滤）；过滤条件对每一路生效，合并后再按同一条件收口。
     * <p><b>多路的补采按路数收敛</b>：≤2 路开（每路补 1 次、最坏 topK 翻倍，总 KNN 成本 ≤4 倍，
     * 且多路本就为拆子问题取多样性，收益最大）；≥3 路不开——N 路同步放大 KNN 而
     * {@code multiSearchPool} 线程有限（随 chat.pipelineThreads 联动，终归有上界），成本乘路数后超时风险陡增，此时归并后的多路共识与
     * 多样性收益已能覆盖名额损失。
     */
    public List<Hit> searchMulti(List<String> queries, RetrievalDiag diag,
            java.util.Collection<String> kbIds, boolean adaptiveTopK, RetrievalFilter filter) {
        RetrievalFilter rf = filter == null ? RetrievalFilter.NONE : filter;
        if (queries == null || queries.isEmpty()){ return List.of(); }
        List<String> qs = queries.stream().map(String::trim).filter(q -> !q.isBlank()).distinct().toList();
        if (qs.size() <= 1) {
            return qs.isEmpty() ? List.of() : search(qs.get(0), diag, kbIds, adaptiveTopK, rf);
        }
        syncMultiSearchSize();
        try {
            // 本轮参数覆盖（全局 < 知识库 < 智能体的合并结果）：ThreadLocal 不随任务提交跨线程继承，
            // 必须在提交前取快照、在子线程内重放；否则多路并行检索静默退化为全局配置（库级/智能体级策略全丢）
            Map<String, String> runOverrides = configService.currentOverrides();
            // 身份同理不跨线程：RequestUser 是裸 ThreadLocal，池线程里 loadVisibleKbIds 按 SYSTEM 判定
            // → 私有/部门共享库静默搜不到（评测基线与单路口径不一致的根源）。发起线程取快照、
            // 子线程 callAs 重放；调用线程没装载身份时重放的就是 SYSTEM，与现状等价、不会更差
            RequestUser.Snapshot identity = RequestUser.snapshot();
            // 多路是否开补采：按「路数 × 补采倍数」的总 KNN 成本设闸。
            // 补采只补 1 次但 topK 最高放大到 MAX_TOPK_CAP(=60)，即单路最坏 2 倍 KNN；
            // N 路并行时总成本是 N×2 倍，而 multiSearchPool 只有 4 线程——4 路开补采等于把
            // 向量路 KNN 打满 8 倍，超时风险陡增。故按路数收敛：≤2 路开（成本可控且收益最大，
            // 拆子问题本就为多样性），≥3 路不开（此时归并后的多路共识与多样性收益已能覆盖名额损失）。
            boolean multiSupplement = adaptiveTopK && qs.size() <= 2;
            List<CompletableFuture<List<Hit>>> futures = qs.stream()
                    .map(q -> CompletableFuture.supplyAsync(
                            () -> RequestUser.callAs(identity, () ->
                                    runWithOverrides(runOverrides, () -> search(q, diag, kbIds, multiSupplement, rf))),
                            multiSearchPool))
                    .toList();
            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                    .get(configService.getInt("retrieval.searchTimeoutMs", 8000), TimeUnit.MILLISECONDS);
            // 合并：同一 knowledgeId 保留 score 最高者（跨 query 分数同体系可直接 max），
            // 并统计每块被几个子查询命中——多路共识是强相关信号：只被一路命中的块可能是某次
            // 改写的偶然召回，而多路都命中说明该块与问题的多个侧面都相关。
            // 多路共识加分沿用与评测共用的常量。
            double consensusBonus = ConfigDefaults.RETRIEVAL_MULTI_CONSENSUS_BONUS;
            Map<String, Hit> merged = new LinkedHashMap<>();
            Map<String, Integer> hitByQueries = new HashMap<>();
            for (CompletableFuture<List<Hit>> f : futures) {
                List<Hit> hits = f.isDone() ? f.getNow(List.of()) : List.of();
                for (Hit h : hits) {
                    hitByQueries.merge(h.knowledgeId(), 1, Integer::sum);
                    merged.merge(h.knowledgeId(), h, (a, b) -> a.score() >= b.score() ? a : b);
                }
            }
            List<Hit> result = new ArrayList<>(merged.values());
            if (consensusBonus > 0) {
                // 加成 = (命中路数-1) × bonus，封顶 2×bonus（3 路以上不再增长，防极端放大挤掉高分块）
                for (int i = 0; i < result.size(); i++) {
                    Hit h = result.get(i);
                    int count = hitByQueries.getOrDefault(h.knowledgeId(), 1);
                    if (count >= 2) {
                        double bonus = Math.min(count - 1, 2) * consensusBonus;
                        result.set(i, new Hit(h.knowledgeId(), h.docId(), h.title(), h.content(),
                                h.images(), h.score() + bonus, h.chunkIndex(), h.titlePath(),
                                h.rerankScore(), h.kbId()));
                        log.debug("[RAG] 多路共识加分: kid={} 命中路数={} bonus={}", h.knowledgeId(), count, bonus);
                    }
                }
            }
            result.sort((a, b) -> Double.compare(b.score(), a.score()));
            return result;
        } catch (Exception e) {
            // fail-loud：多路检索超时/失败，降级首路（不再静默）
            if (diag != null){ diag.multiTimeout(); }
            log.warn("[FAIL-LOUD] 多路检索超时/失败，降级首路: {}", e.getMessage());
            return search(qs.get(0), diag, kbIds, false, rf);
        }
    }

    /**
     * 在子线程内重放本轮参数覆盖后执行检索。
     * <p>覆盖值取自调用线程的快照（{@link ConfigService#currentOverrides()}），子线程用完必须清：
     * multiSearchPool 是复用池，残留会让下一轮请求继承上一轮的库/智能体检索策略。
     */
    private List<Hit> runWithOverrides(Map<String, String> overrides, java.util.function.Supplier<List<Hit>> task) {
        if (overrides == null || overrides.isEmpty()){ return task.get(); }
        configService.putOverrides(overrides);
        try {
            return task.get();
        } finally {
            configService.clearOverride();
        }
    }

    /**
     * 向量召回（独立方法，供检索调试复用）
     */
    public List<Document> vectorSearch(String query) {
        return vectorSearch(query, null, null);
    }

    /**
     * 带诊断的向量召回（fail-loud：单路失败/降级写入 diag）；kbIds 限定知识库（空=全部库分组检索）。
     * <p><b>严格按配置 topK 取一次，不补采</b>——调试面板要展示的就是「当前配置下的真实召回」，
     * 补采会掩盖 topK 被权限吃掉的事实。需要生产问答的补采行为请走 {@link #search(String, RetrievalDiag, java.util.Collection, boolean)}。
     */
    public List<Document> vectorSearch(String query, RetrievalDiag diag, java.util.Collection<String> kbIds) {
        return vectorSearch(new VectorSpec(query, diag, kbIds, 0, kbRetrievalParams.forScope(kbIds),
                RetrievalFilter.NONE));
    }

    /** 带元数据过滤的向量召回（调试面板对照用；不补采，与上一重载同口径） */
    public List<Document> vectorSearch(String query, RetrievalDiag diag, java.util.Collection<String> kbIds,
                                       RetrievalFilter filter) {
        return vectorSearch(new VectorSpec(query, diag, kbIds, 0, kbRetrievalParams.forScope(kbIds),
                filter == null ? RetrievalFilter.NONE : filter));
    }

    /**
     * 试检索用：按<b>知识块 id</b> 汇总原始向量分。
     * <p>必须与融合路同口径解析附加索引（QA 问法 / 父子子块）→ 来源块：直接拿 vector id 去对
     * {@code Hit.knowledgeId()} 会全部落空（附加索引的 id 不是块 id），前端就只能看到「向量 —」。
     */
    public java.util.Map<String, Double> vectorScoreByKnowledge(String query, java.util.Collection<String> kbIds) {
        List<Document> docs = vectorSearch(query, null, kbIds);
        if (docs == null || docs.isEmpty()){ return java.util.Map.of(); }
        Map<String, Knowledge> kidMap = eligibility.loadKnowledgeBatch(docs);
        Map<String, Double> out = new java.util.HashMap<>();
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

    /**
     * 向量召回；{@code minWantedHits} = 通过可见性判定的目标条数（&lt;=0 表示不补采，按配置 topK 取一次）。
     *
     * <p><b>为什么需要补采（治本点）</b>：文档级 ACL 是<b>晚绑定</b>——向量路先按 topK 取候选，
     * 再由 {@link #loadEligibleDocIdsOfHits} 剔除无权文档。于是「topK 配额」被同库内的无权文档占掉，
     * 用户实际拿到的有效命中少于 topK（私有文档占比越高损失越大），而系统以为召回正常。
     * 本方法把固定配额改成<b>「要够 N 条有效结果才停」</b>：先按配置 topK 取一次，
     * 若因权限被剔除导致有效条数不足，按保留率放大 topK <b>补采一次</b>，过滤仍由调用方做。
     * 权限过滤从「削减结果」变成「参与配额计算」。
     *
     * <p><b>为什么不做「文档级 ACL 下推索引」</b>：
     * 下推要求权限变更时重写向量标签，而标签陈旧即越权；且要覆盖 6 处写入点 + QA/子块附加索引，
     * 极易做漏。补采是纯读侧优化，不碰任何写入路径，风险面小得多。
     *
     * <p><b>边界（安全与成本）</b>：
     * <ul>
     *   <li>最多补采 <b>1 次</b>，不递归——避免可见集合极小时反复放大把 KNN 打满；</li>
     *   <li>放大后 topK 有硬上限 {@value #MAX_TOPK_CAP}；</li>
     *   <li>只在<b>确实有东西被剔除且仍不足</b>时补：全部可见（保留率=1）不放大；
     *       <b>全被剔除（保留率=0）也不放大</b>——那是「该用户对命中库无权」，属权限配置/可见集合问题，
     *       放大 topK 既无意义（还是那些文档）又像在掩盖问题；</li>
     *   <li>计数失败不补采（保持初召回）：补采是<em>优化</em>不是安全手段，权限判定始终由晚绑定兜底。</li>
     * </ul>
     */
    /** 向量检索参数包：查询/诊断/库范围/补采目标/库级参数/过滤条件。 */
    private record VectorSpec(String query, RetrievalDiag diag, java.util.Collection<String> kbIds,
                              int minWantedHits, Map<String, KbRetrievalParamService.Params> params,
                              RetrievalFilter filter) {
    }

    private List<Document> vectorSearch(VectorSpec s) {
        String query = s.query();
        RetrievalDiag diag = s.diag();
        java.util.Collection<String> kbIds = s.kbIds();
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
        } catch (Exception e) {
            // fail-loud：向量路失败不再静默空
            if (diag != null){ diag.vectorFailed(e.getMessage()); }
            log.warn("[FAIL-LOUD] 向量检索失败: {}", e.getMessage());
            return List.of();
        }
    }



    /** 标签等值匹配的 LIKE 模式：归一化后前后加逗号，转义通配符 */

    /** 补采放大后的 topK 硬上限：防止「几乎全被剔除」时把 KNN 打成重负载 */
    private static final int MAX_TOPK_CAP = 60;

    /** 本轮向量召回基准（补采放大基准）：各库库级 topK 取最大；范围无库时走内置默认 */
    private int roundVectorTopK(Map<String, KbRetrievalParamService.Params> params) {
        return params.values().stream().mapToInt(KbRetrievalParamService.Params::vectorTopK)
                .max().orElse(ConfigDefaults.RETRIEVAL_VECTOR_TOP_K);
    }


    /**
     * 逐库检索并合并（多库时向量空间互不相通，必须逐库查后归并；阈值与召回条数也逐库取）。
     * {@code topK} 仅补采放大时 >0（强制各库用放大值）；初召回传 0 = 各库用自己的库级 topK。
     */
    /** 逐库检索参数包：各库向量库实例/查询/过滤/放大 topK/诊断/库级参数。 */
    private record AcrossSpec(Map<String, VectorStore> stores, String query, String aclFilter,
                              int topK, RetrievalDiag diag,
                              Map<String, KbRetrievalParamService.Params> params) {
    }

    private List<Document> similaritySearchAcross(AcrossSpec spec) {
        Map<String, VectorStore> stores = spec.stores();
        String query = spec.query();
        String aclFilter = spec.aclFilter();
        int topK = spec.topK();
        RetrievalDiag diag = spec.diag();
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
            String aclFilter, RetrievalDiag diag) {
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
    private Map<String, VectorStore> resolveVectorStores(java.util.Collection<String> kbIds) {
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
        java.util.LinkedHashMap<String, VectorStore> out = new java.util.LinkedHashMap<>();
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









    /** 向量命中自带的库门字段（DocumentAclTags.FIELD_KB_ID）；RedisVectorStore 可能丢 metadata，调用方须兜底 */


    /** 关键词命中并入已有向量命中：保留向量侧标题/正文/图片，补 docId 与章节路径（双命中叠加） */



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
    private Set<String> resolvePushdownDocIds(RetrievalFilter f, RetrievalDiag diag) {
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

    /** 向量路文档范围下推的条数上限：超过它就不拼表达式，改由资格判定 + 补采（太长的 TAG IN 会拖垮 KNN） */
    private static final int DOC_FILTER_PUSHDOWN_MAX = 256;

    // ==================== 关键词召回（委托 KeywordRecallService） ====================

    public List<Knowledge> keywordSearch(String query) {
        return keywordRecall.keywordSearch(query);
    }

    public List<Knowledge> keywordSearch(String query, RetrievalDiag diag) {
        return keywordRecall.keywordSearch(query, adapter(diag));
    }

    public List<Knowledge> keywordSearch(String query, RetrievalDiag diag, int limit) {
        return keywordRecall.keywordSearch(query, adapter(diag), limit);
    }

    public List<Knowledge> keywordSearch(String query, RetrievalDiag diag, int limit, RetrievalFilter filter) {
        return keywordRecall.keywordSearch(query, adapter(diag), limit, filter);
    }

    /** RetrievalDiag → 关键词诊断回调适配（null 安全）。 */
    private static KeywordRecallService.Diagnostics adapter(RetrievalDiag diag) {
        if (diag == null){ return null; }
        return new KeywordRecallService.Diagnostics() {


            @Override public void keywordEngine(String engine) { diag.keywordEngine(engine); }

            @Override public void keywordFailed() { diag.keywordFailed(); }

            @Override public void keywordBusy() { diag.keywordBusy(); }

            @Override public void keywordFallback() { diag.keywordFallback(); }
        };
    }


}
