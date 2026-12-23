package com.wenqu.ai.service.knowledge;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Service;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.retrieval.RetrievalEligibilityService;
import com.wenqu.ai.service.retrieval.RetrievalFilter;
import com.wenqu.ai.thread.ManagedPools;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 关键词召回（从 {@link HybridRetrievalService} 抽出的独立协作者）。
 *
 * <p>Meilisearch 外部索引优先（中文分词 + 相关度），不可用/无命中时降级 MySQL 词元 LIKE；
 * 两条实现返回同一契约：{@code List<Knowledge>} 且已填充 kwScore/titleHit/hitTerms/totalTerms。
 * 带文档级条件时强制走 MySQL（条件写进 {@code doc_id IN (SELECT ...)}，LIMIT 作用在过滤之后）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KeywordRecallService {

    /** 关键词路诊断回调（解耦 RetrievalDiag 的具体类型，只暴露关键词需要的四个信号）。 */
    public interface Diagnostics {
        void keywordEngine(String engine);

        void keywordFailed();

        void keywordBusy();

        void keywordFallback();
    }

    private final KeywordExtractor keywordExtractor;
    private final KeywordIndexService keywordIndexService;
    private final KnowledgeChunkLoader chunkLoader;
    private final ConfigService configService;

    private long keywordTimeoutMs() { return configService.getInt("retrieval.keywordTimeoutMs", 800); }

    private int keywordLimit() { return configService.getInt("retrieval.keywordLimit", 20); }

    /** 关键词 SQL 里显式 docId 列表的绑定上限：更大范围是非选择性的，交给资格判定与补采 */
    private static final int DOC_ID_SQL_BIND_MAX = 200;

    /** SQL 片段（固定模板 + 顺序绑定值）；模板里的 {n} 与 values 下标一一对应 */
    private record SqlFragment(String sql, List<Object> values) {}

    /**
     * MySQL 关键词降级检索池：唯一用途是给阻塞式 LIKE 查询套上超时（keywordTimeoutMs）。
     * 必须独立于 multiSearchPool：searchMulti 的外层任务跑在 multiSearchPool 上，其内部
     * 会调到本方法，同池嵌套提交会在 4 个线程被外层占满时让内层任务永远等不到线程（starvation）。
     * 也不用共享池：队列满时共享池的拒绝策略会阻塞调用方，把压力反弹成请求延迟。
     * 本池队列满即 AbortPolicy 拒绝 → 调用方降级为空结果（关键词路本身就是可选增强）。
     */
    private final ThreadPoolExecutor keywordFallbackPool = ManagedPools.register("keyword-mysql",
            new ThreadPoolExecutor(
            2, 2, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(16),
            r -> {
                Thread t = new Thread(r, "keyword-mysql");
                t.setDaemon(true);
                return t;
            }, new ThreadPoolExecutor.AbortPolicy()));

    @jakarta.annotation.PreDestroy
    void shutdownPool() {
        keywordFallbackPool.shutdownNow();
    }

    /**
     * 关键词检索：按 keyword.engine 分派——
     * meilisearch（可用时）走外部索引（中文分词 + 相关度打分）；否则/不可用时降级 MySQL 词元 LIKE。
     * 两条实现返回同一契约：List&lt;Knowledge&gt; 且已填充 kwScore/titleHit/hitTerms/totalTerms。
     */
    public List<Knowledge> keywordSearch(String query) {
        return keywordSearch(query, null);
    }

    /** 带诊断的关键词检索（fail-loud：Meili 不可用/降级 MySQL/繁忙跳过写入 diag） */
    public List<Knowledge> keywordSearch(String query, Diagnostics diag) {
        return keywordSearch(query, diag, 0);
    }

    /**
     * 带诊断 + 指定召回上限的关键词检索。{@code limit}<=0 时回落 {@link #keywordLimit()}
     * （显式线程覆盖仍生效）；主检索链路传按轮解析的库级值（参与库最大值）。
     */
    public List<Knowledge> keywordSearch(String query, Diagnostics diag, int limit) {
        return keywordSearch(query, diag, limit, RetrievalFilter.NONE);
    }

    /**
     * 带元数据过滤的关键词检索。
     *
     * <p><b>带文档条件时强制走 MySQL 路</b>：Meilisearch 索引里没有标签/类型/时间这些可过滤字段，
     * 只能先取 topN 再后置过滤——与改造前「召回后削薄」是同一个病。MySQL 路可以把条件写进
     * {@code doc_id IN (SELECT ...)}，让 {@code LIMIT} 作用在过滤之后，是精确的。
     * 代价是 LIKE 更慢，但有 {@code keywordTimeoutMs} 兜底；这条取舍写进 diag 供面板展示。
     */
    public List<Knowledge> keywordSearch(String query, Diagnostics diag, int limit, RetrievalFilter filter) {
        List<String> terms = keywordExtractor.extract(query);
        if (terms.isEmpty()){ return List.of(); }
        // LIMIT 必须在调用线程求值：supplyAsync 内跑在 commonPool 线程，ThreadLocal 参数覆盖（评估扫参）传不进去
        int lim = limit > 0 ? limit : keywordLimit();
        RetrievalFilter f = filter == null ? RetrievalFilter.NONE : filter;
        if (f.requiresDocument()) {
            if (diag != null){ diag.keywordEngine("mysql(filter)"); }
            return keywordSearchMysql(terms, lim, diag, f);
        }
        if (keywordIndexService.isAvailable()) {
            List<Knowledge> hits = keywordSearchMeili(query, terms, lim);
            if (!hits.isEmpty()) {
                if (diag != null){ diag.keywordEngine("meili"); }
                return hits;
            }
            // 索引空/未重建时不静默返回空，回退 MySQL 保证召回（首次切换引擎未 reindex 的常见场景）
            // 仅调试展示，不扰用户
            if (diag != null){ diag.keywordFallback(); }
            log.debug("[Keyword] Meilisearch 无命中，回退 MySQL 关键词召回");
        } else {
            // fail-loud：Meili 不可用（探测失败/401/冷却期）→ 降级 MySQL 要标记
            if (diag != null){ diag.keywordFailed(); }
            log.warn("[FAIL-LOUD] Meilisearch 不可用，"
                            + "关键词降级 MySQL LIKE（{}）", keywordIndexService.debugUnavailableReason());
        }
        if (diag != null){ diag.keywordEngine("mysql"); }
        return keywordSearchMysql(terms, lim, diag, f);
    }

    /**
     * Meilisearch 关键词召回：索引取 id + 相关度 → 批量载回实体（@TableLogic 自动过滤逻辑删除）
     * → 剔除非生效文档的块（docId 为空的手动知识块保留，与 MySQL 路 isNull(doc_id) 语义一致）
     * → 保持索引给出的相关度顺序，截到 limit
     */
    private List<Knowledge> keywordSearchMeili(String query, List<String> terms, int limit) {
        // 过量取回（×2）为状态过滤留余量，避免被弃用/解析中文档的块挤掉有效命中
        // 传 jieba 分词词元而非原始问句：Meili 默认 matchingStrategy=last（首词必须命中，再从末尾逐词删减），
        // 且中文在 Meili 里按字符切 token——直接传原句时，首字（如"怎/如/什"）不在语料中就会直接 0 命中。
        // 词元以空格分隔可形成正确 token 边界；词元为空时回退原句。
        String meiliQuery = (terms == null || terms.isEmpty()) ? query : String.join(" ", terms);
        List<KeywordIndexService.ScoredId> scored = keywordIndexService.search(meiliQuery, Math.max(limit * 2, limit));
        if (scored.isEmpty()){ return List.of(); }
        Map<String, Double> scoreById = new LinkedHashMap<>();
        for (KeywordIndexService.ScoredId s : scored){ scoreById.put(s.id(), s.score()); }
        Map<String, Knowledge> byId = loadByIds(scoreById.keySet());
        if (byId.isEmpty()){ return List.of(); }
        Set<String> blockedDocIds = chunkLoader.loadNonRetrievableDocIds(byId);
        return keepScoredHits(scoreById, byId, blockedDocIds, terms, limit);
    }

    /** 平台视图批量载回知识块（失败返回空表并降级）。 */
    private Map<String, Knowledge> loadByIds(Set<String> ids) {
        try {
            return chunkLoader.loadByIds(ids);
        } catch (Exception e) {
            log.warn("[Keyword] 批量载回知识块失败，降级 MySQL: {}", e.getMessage());
            return Map.of();
        }
    }

    /** 按索引给出的相关度顺序保留有效命中，截到 limit（剔非生效/停用/已删块）。 */
    private List<Knowledge> keepScoredHits(Map<String, Double> scoreById, Map<String, Knowledge> byId,
                                           Set<String> blockedDocIds, List<String> terms, int limit) {
        List<Knowledge> result = new ArrayList<>();
        for (Map.Entry<String, Double> e : scoreById.entrySet()) {
            if (result.size() >= limit){ break; }
            Knowledge k = byId.get(e.getKey());
            if (k == null){ continue; }// 索引有、库已删（漂移）：跳过，reindex 可修正// 索引有、库已删（漂移）：跳过，reindex 可修正
            if (k.getStatus() != null && k.getStatus() == 1){ continue; }// 块级停用// 块级停用
            String docId = k.getDocId() == null ? null : String.valueOf(k.getDocId());
            if (docId != null && !docId.isBlank() && blockedDocIds.contains(docId)){ continue; }
            k.setKwScore(e.getValue());   // Meilisearch _rankingScore 已是 0~1 绝对分，直接进融合
            fillTermStats(k, terms);
            result.add(k);
        }
        return result;
    }

    /** 回填词元命中统计（hitTerms/totalTerms 供检索调试展示） */
    private void fillTermStats(Knowledge k, List<String> terms) {
        int hit = 0;
        for (String term : terms) {
            if (countOccurrences(k.getContent(), term) > 0 || countOccurrences(k.getTitle(), term) > 0){ hit++; }
        }
        k.setHitTerms(hit);
        k.setTotalTerms(terms.size());
        k.setTitleHit(k.getTitle() != null && terms.stream().anyMatch(k.getTitle()::contains));
    }

    /**
     * MySQL 关键词召回（降级路径）：词元 OR LIKE（content/title），自动排除非生效文档；
     * 命中后按词频加权（tf×idf，标题词频×2）在命中集内归一化到 kwScore（0~1）。
     * 注意：LIKE 无法走索引，知识块量大时依赖 keywordTimeoutMs 超时兜底。
     */
    private List<Knowledge> keywordSearchMysql(List<String> terms, int limit) {
        return keywordSearchMysql(terms, limit, null);
    }

    /** 带诊断的 MySQL 关键词召回（fail-loud：繁忙/超时跳过整路写入 diag） */
    private List<Knowledge> keywordSearchMysql(List<String> terms, int limit, Diagnostics diag) {
        return keywordSearchMysql(terms, limit, diag, RetrievalFilter.NONE);
    }

    /**
     * 带元数据过滤的 MySQL 关键词召回：条件拼进 {@code doc_id IN (SELECT ...)} 子查询，
     * 让 {@code LIMIT} 作用在过滤之后——这是「标签收窄后结果变少」的根治点，而不是召回后再剔。
     */
    private List<Knowledge> keywordSearchMysql(List<String> terms, int limit, Diagnostics diag,
                                               RetrievalFilter filter) {
        RetrievalFilter f = filter == null ? RetrievalFilter.NONE : filter;
        Future<List<Knowledge>> future;
        try {
            future = keywordFallbackPool.submit(() -> {
                QueryWrapper<Knowledge> wrapper = new QueryWrapper<>();
                // 块级停用过滤（status 默认 0）
                wrapper.eq("status", 0);
                if (f.requiresDocument()) {
                    SqlFragment docPredicate = buildDocumentPredicate(f);
                    if (docPredicate == null){ return List.of(); }
                    wrapper.apply(docPredicate.sql(), docPredicate.values().toArray());
                } else {
                    // WHERE doc_id IN (生效文档) AND ((content LIKE ? OR title LIKE ?) OR ...)
                    wrapper.and(w -> w.inSql("doc_id", "SELECT id FROM c_ai_document WHERE status=0 AND deleted=0")
                            .or().isNull("doc_id"));
                }
                // 词元之间必须是 OR（任一命中即可）——用 or(Consumer) 承载后续词元。
                // 注意不能写成 `w.or(); w.and(t -> ...)`：and(Consumer) 会强制以 AND 连接该嵌套段，
                // 把前一个 or() 覆盖掉，词元被 AND 串联（词元越多命中越少，长问句直接 0 命中）。
                wrapper.and(w -> {
                    for (int i = 0; i < terms.size(); i++) {
                        String term = terms.get(i);
                        if (i == 0) {
                            w.and(t -> t.like("content", term).or().like("title", term));
                        } else {
                            w.or(t -> t.like("content", term).or().like("title", term));
                        }
                    }
                });
                wrapper.last("LIMIT " + limit);
                // 平台视图查询：可见性已由 doc_id IN (生效/可见文档) 谓词在 SQL 里强制，
                // 租户闸不能再按当前租户滤掉 tenant_id=default 的官方手册块。
                List<Knowledge> hits = chunkLoader.selectKnowledge(wrapper);
                if (hits.isEmpty()){ return hits; }
                return scoreKeywordHits(hits, terms);
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            // 队列已满（LIKE 查询积压）或已停机：跳过关键词路，向量路结果照常返回（fail-loud 标记）
            if (diag != null){ diag.keywordBusy(); }
            log.warn("[FAIL-LOUD] 关键词降级检索繁忙，本次跳过关键词召回");
            return List.of();
        }
        try {
            return future.get(keywordTimeoutMs(), TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            // 取消：未开始的任务直接出队，避免超时后仍堆积无人取用的慢 LIKE 查询
            future.cancel(true);
            // fail-loud：关键词路失败/超时不再静默空
            if (diag != null){ diag.keywordBusy(); }
            log.warn("[FAIL-LOUD] 关键词检索失败/超时: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 把元数据条件编译成 {@code doc_id IN (SELECT ...)} 子查询（关键词路专用）。
     * <p>标签用「归一化后 LIKE」做等值匹配：只归一化分隔符周围的空白与中文逗号，保留标签内部的空格；
     * 不能直接用 {@code FIND_IN_SET}——分隔符后的空格会让值对不上。
     */
    private SqlFragment buildDocumentPredicate(RetrievalFilter f) {
        if (f.docIds() != null && f.docIds().isEmpty()){ return null; }
        if (f.kbIds() != null && f.kbIds().isEmpty()){ return null; }
        StringBuilder sb = new StringBuilder("doc_id IN (SELECT d.id FROM c_ai_document d WHERE"
                + " d.deleted = 0 AND d.status = 0");
        List<Object> values = new ArrayList<>();
        appendInFilters(sb, values, f);
        appendTagFilter(sb, values, f);
        sb.append(')');
        return new SqlFragment(sb.toString(), values);
    }

    /** IN 类与时间/归属类条件（id/库/类型/创建人/时间区间）。 */
    private static void appendInFilters(StringBuilder sb, List<Object> values, RetrievalFilter f) {
        if (f.docIds() != null && f.docIds().size() <= DOC_ID_SQL_BIND_MAX) {
            appendIn(sb, values, "d.id", f.docIds());
        }
        if (f.kbIds() != null) {
            appendIn(sb, values, "d.kb_id", f.kbIds());
        }
        if (f.fileTypes() != null && !f.fileTypes().isEmpty()) {
            appendIn(sb, values, "d.file_type", f.fileTypes());
        }
        if (f.createdBy() != null) {
            sb.append(" AND d.created_by = {").append(values.size()).append('}');
            values.add(f.createdBy());
        }
        if (f.updatedAfter() != null) {
            sb.append(" AND d.update_time >= {").append(values.size()).append('}');
            values.add(f.updatedAfter());
        }
        if (f.updatedBefore() != null) {
            sb.append(" AND d.update_time < {").append(values.size()).append('}');
            values.add(f.updatedBefore());
        }
    }

    /** 标签条件：归一化后 LIKE 做等值匹配（保留标签内部空格，不能 FIND_IN_SET）。 */
    private static void appendTagFilter(StringBuilder sb, List<Object> values, RetrievalFilter f) {
        if (f.tags() == null || f.tags().isEmpty()){ return; }
        sb.append(" AND (");
        int i = 0;
        for (String tag : f.tags()) {
            if (i++ > 0){ sb.append(" OR "); }
            sb.append("CONCAT(',', REGEXP_REPLACE(REGEXP_REPLACE(d.tags,'，',','), '\\s*,\\s*', ','), ',') LIKE {")
                    .append(values.size()).append('}');
            values.add(RetrievalEligibilityService.tagLikePattern(tag));
        }
        sb.append(')');
    }

    private static void appendIn(StringBuilder sb, List<Object> values, String field, Set<String> vals) {
        sb.append(" AND ").append(field).append(" IN (");
        int i = 0;
        for (String v : vals) {
            if (i++ > 0){ sb.append(", "); }
            sb.append('{').append(values.size()).append('}');
            values.add(v);
        }
        sb.append(')');
    }

    /**
     * 词频加权打分（A3）：tf×idf，标题词频×2，min(tf,3) 封顶防极端词频；命中集内归一化到 0~1
     */
    private List<Knowledge> scoreKeywordHits(List<Knowledge> hits, List<String> terms) {
        // 词元在命中集内的文档频率（IDF 用）
        Map<String, Integer> df = new HashMap<>();
        for (Knowledge k : hits) {
            for (String term : terms) {
                if (countOccurrences(k.getContent(), term) > 0 || countOccurrences(k.getTitle(), term) > 0) {
                    df.merge(term, 1, Integer::sum);
                }
            }
        }
        double maxScore = 0;
        for (Knowledge k : hits) {
            int hitTermCount = 0;
            double score = 0;
            for (String term : terms) {
                int tf = countOccurrences(k.getContent(), term) + 2 * countOccurrences(k.getTitle(), term);
                if (tf == 0){ continue; }
                hitTermCount++;
                double idf = Math.log(1 + (double) hits.size() / Math.max(1, df.getOrDefault(term, 1)));
                score += Math.min(tf, 3) * idf;
            }
            k.setHitTerms(hitTermCount);
            k.setTotalTerms(terms.size());
            k.setTitleHit(k.getTitle() != null && terms.stream().anyMatch(k.getTitle()::contains));
            k.setKwScore(score);
            maxScore = Math.max(maxScore, score);
        }
        // 归一化 0~1（最大加权分映射为 1）
        for (Knowledge k : hits) {
            k.setKwScore(maxScore > 0 ? k.getKwScore() / maxScore : 0);
        }
        return hits;
    }

    /**
     * 统计子串出现次数（不重叠）
     */
    private int countOccurrences(String text, String term) {
        if (text == null || text.isEmpty() || term == null || term.isEmpty()){ return 0; }
        int count = 0, idx = 0;
        while ((idx = text.indexOf(term, idx)) >= 0) {
            count++;
            idx += term.length();
        }
        return count;
    }

}
