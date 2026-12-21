package com.wenqu.ai.service.retrieval;

import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.model.Knowledge;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import com.wenqu.ai.service.knowledge.KbRetrievalParamService;
import com.wenqu.ai.service.knowledge.KeywordRecallService;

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
@RequiredArgsConstructor(onConstructor_ = @Autowired)
public class HybridRetrievalService {

    /** 关键词召回（Meili + MySQL 降级，独立协作者） */
    private final KeywordRecallService keywordRecall;
    /** 库级检索参数（阈值/权重逐库生效；不依赖本服务，无环） */
    private final KbRetrievalParamService kbRetrievalParams;
    /** 资格判定与元数据过滤（可见性/元数据/非生效文档/正文载回；只读协作者） */
    private final RetrievalEligibilityService eligibility;
    /** 向量召回协作者（可见库收窄 + 下推 + 逐库 KNN + 补采） */
    private final HybridVectorSearcher vectorSearcher;
    /** 融合装配协作者（加权合成 + 排序 + 图扩展） */
    private final HybridFusionAssembler fusionAssembler;
    /** 多路并行检索协作者（线程池 + 参数/身份快照重放 + 共识加分） */
    private final HybridMultiSearchExecutor multiSearchExecutor;

    /**
     * 兼容旧测试直接构造的签名（15 个参数全部忽略、依赖均为 null）：测试匿名子类只覆写
     * {@code search}/{@code searchMulti} 入口，不触发真实检索实现。Spring 注入走上面的生成构造器。
     */
    public HybridRetrievalService(Object o1, Object o2, Object o3, Object o4, Object o5,
                           Object o6, Object o7, Object o8, Object o9, Object o10,
                           Object o11, Object o12, Object o13, Object o14, Object o15) {
        this(null, null, null, null, null, null);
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
        private final AtomicInteger metaFiltered =
                new AtomicInteger(); // 被元数据条件剔除的候选数（多路并行时累加）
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
    public List<Hit> search(String query, RetrievalDiag diag, Collection<String> kbIds) {
        return search(query, diag, kbIds, false);
    }

    /**
     * @param kbIds 限定检索的知识库（空=全部）
     * @param adaptiveTopK 是否启用「权限有效召回」补采（见 {@link #vectorSearch}）。
     *        <b>{@code false} 时严格按配置 topK 取一次</b>——量化评估与检索调试必须走此路。
     *        生产问答走 {@code true}，让权限过滤参与配额计算。
     */
    public List<Hit> search(String query, RetrievalDiag diag, Collection<String> kbIds,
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
    public List<Hit> search(String query, RetrievalDiag diag, Collection<String> kbIds,
            boolean adaptiveTopK, RetrievalFilter filter) {
        RetrievalFilter rf = filter == null ? RetrievalFilter.NONE : filter;
        if (isExplicitlyEmpty(rf.kbIds()) || isExplicitlyEmpty(rf.docIds())) {
            if (diag != null){ diag.filterPushdown("none"); }
            return List.of();
        }
        // 本轮真正要搜的库：智能体库界 ∩ @ 知识库收窄（两者都空=不限；交集为空=无结果）
        Collection<String> scopeKbIds = effectiveKbScope(kbIds, rf.kbIds());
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
        List<Document> vectorDocs = vectorSearcher.vectorSearch(new HybridVectorSearcher.VectorSpec(query,
                diag, scopeKbIds, supplement ? roundVectorTopK(params) : 0, params, ef));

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
        if (diag != null){ diag.addMetaFiltered(eligible.metaRejected()); }

        // 5. 融合、计分、排序与图扩展由融合协作者完成
        HybridFusionAssembler.FusionInput fusionInput = new HybridFusionAssembler.FusionInput(
                vectorDocs, kwDocs, kidMap, blockedDocIds, eligible.docIds(), docKb, params, defaults,
                diag, ef.requiresDocument(), scopeKbIds, ef);
        return fusionAssembler.fuse(fusionInput);
    }

    /** null=不限；空集=明确「无结果」（不能当不限处理） */
    private static boolean isExplicitlyEmpty(Set<String> s) {
        return s != null && s.isEmpty();
    }

    /**
     * 本轮真正要搜的库：库界（智能体墙）∩ 过滤条件里的库（@ 知识库收窄）。
     * 两者都为空 = 不限；交集为空 = 无结果（调用方早退）。
     */
    private static Collection<String> effectiveKbScope(Collection<String> wallKbIds,
                                                       Set<String> filterKbIds) {
        boolean wallEmpty = wallKbIds == null || wallKbIds.isEmpty();
        if (wallEmpty){ return filterKbIds; }
        if (filterKbIds == null){ return wallKbIds; }
        Set<String> out = new LinkedHashSet<>(wallKbIds);
        out.retainAll(filterKbIds);
        return out;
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

    public List<Hit> searchMulti(List<String> queries, RetrievalDiag diag, Collection<String> kbIds) {
        return searchMulti(queries, diag, kbIds, false);
    }

    /**
     * 多路检索；{@code adaptiveTopK} 见 {@link #search(String, RetrievalDiag, Collection, boolean)}。
     * <p><b>多路的补采按路数收敛</b>：≤2 路开（每路补 1 次、最坏 topK 翻倍，总 KNN 成本 ≤4 倍，
     * 且多路本就为拆子问题取多样性，收益最大）；≥3 路不开——N 路同步放大 KNN 而
     * {@code multiSearchPool} 线程有限（随 chat.pipelineThreads 联动，终归有上界），成本乘路数后超时风险陡增，此时归并后的多路共识与
     * 多样性收益已能覆盖名额损失。
     */
    public List<Hit> searchMulti(List<String> queries, RetrievalDiag diag,
            Collection<String> kbIds, boolean adaptiveTopK) {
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
            Collection<String> kbIds, boolean adaptiveTopK, RetrievalFilter filter) {
        RetrievalFilter rf = filter == null ? RetrievalFilter.NONE : filter;
        if (queries == null || queries.isEmpty()){ return List.of(); }
        List<String> qs = queries.stream().map(String::trim).filter(q -> !q.isBlank()).distinct().toList();
        if (qs.size() <= 1) {
            return qs.isEmpty() ? List.of() : search(qs.get(0), diag, kbIds, adaptiveTopK, rf);
        }
        return multiSearchExecutor.searchMulti(
                new HybridMultiSearchExecutor.SearchSpec(qs, diag, kbIds, adaptiveTopK, rf),
                (q, d, k, a, f) -> search(q, d, k, a, f));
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
     * 补采会掩盖 topK 被权限吃掉的事实。需要生产问答的补采行为请走 {@link #search(String, RetrievalDiag, Collection, boolean)}。
     */
    public List<Document> vectorSearch(String query, RetrievalDiag diag, Collection<String> kbIds) {
        return vectorSearcher.vectorSearch(query, diag, kbIds, RetrievalFilter.NONE);
    }

    /** 带元数据过滤的向量召回（调试面板对照用；不补采，与上一重载同口径） */
    public List<Document> vectorSearch(String query, RetrievalDiag diag, Collection<String> kbIds,
                                       RetrievalFilter filter) {
        return vectorSearcher.vectorSearch(query, diag, kbIds, filter);
    }

    /**
     * 试检索用：按<b>知识块 id</b> 汇总原始向量分。
     * <p>必须与融合路同口径解析附加索引（QA 问法 / 父子子块）→ 来源块：直接拿 vector id 去对
     * {@code Hit.knowledgeId()} 会全部落空（附加索引的 id 不是块 id），前端就只能看到「向量 —」。
     */
    public Map<String, Double> vectorScoreByKnowledge(String query, Collection<String> kbIds) {
        return vectorSearcher.vectorScoreByKnowledge(query, kbIds);
    }

    /** 向量命中自带的库门字段（DocumentAclTags.FIELD_KB_ID）；RedisVectorStore 可能丢 metadata，调用方须兜底 */

    /** 本轮向量召回基准（补采放大基准）：各库库级 topK 取最大；范围无库时走内置默认 */
    private static int roundVectorTopK(Map<String, KbRetrievalParamService.Params> params) {
        return params.values().stream().mapToInt(KbRetrievalParamService.Params::vectorTopK)
                .max().orElse(ConfigDefaults.RETRIEVAL_VECTOR_TOP_K);
    }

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
