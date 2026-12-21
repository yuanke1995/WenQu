package com.wenqu.ai.service.retrieval;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Service;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.service.document.DocumentAclTags;
import com.wenqu.ai.service.knowledge.KnowledgeBaseService;
import com.wenqu.ai.service.knowledge.KnowledgeChunkLoader;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService;
import com.wenqu.ai.util.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 检索资格判定与元数据过滤（从 {@link HybridRetrievalService} 抽出的只读协作者）。
 *
 * <p>只回答「这些命中里哪些能进上下文」：文档可见性（库门）、元数据条件、非生效文档排除、
 * 知识块正文的批量载回、以及可精确下推的文档范围解析。不发起向量/关键词召回，也不改任何写入路径。
 *
 * <p><b>安全方向不变</b>：可见库查询失败 → 返回 null（调用方退回无下推）或空集（fail-closed）；
 * 命中文档查询失败 → 空集。绝不因一次 DB 抖动放行越权内容。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RetrievalEligibilityService {

    private final KnowledgeChunkLoader chunkLoader;
    private final AiDocumentMapper documentMapper;
    private final ResourceVisibilityService resourceVisibilityService;
    private final KnowledgeBaseService knowledgeBaseService;
    private final DocumentAclTags documentAclTags;

    /** 标签列等值匹配表达式（前后补逗号 + 归一化全角逗号/空白，转义通配符由 {@link #tagLikePattern} 负责）。 */
    private static final String TAG_MATCH_SQL =
            "CONCAT(',', REGEXP_REPLACE(REGEXP_REPLACE(tags,'，',','), '\\\\s*,\\\\s*', ','), ',') LIKE {0}";

    /** 资格判定结果：可进入上下文的文档 id 集合 + 被元数据条件剔除的条数（诊断用）。 */
    public record Eligibility(Set<String> docIds, int metaRejected) {}


    /** 标签等值匹配的 LIKE 模式：归一化后前后加逗号，转义通配符 */
    public static String tagLikePattern(String tag) {
        String t = tag == null ? "" : tag.trim();
        StringBuilder sb = new StringBuilder("%,");
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '%' || c == '_' || c == '\\'){ sb.append('\\'); }
            sb.append(c);
        }
        sb.append(",%");
        return sb.toString();
    }

    /**
     * 统计本轮向量命中里<b>通过「可见 + 元数据条件」判定</b>的条数（只计数，不做任何权限决策）。
     * 可见性唯一出口 = {@code ResourceVisibilityService}，元数据唯一出口 = {@link RetrievalFilter}；
     * 此处只借用两者判定做配额估算，最终过滤仍在 {@code search()} 内进行——补采只决定「多取多少」，
     * 绝不参与权限放行。
     */
    public int countVisibleHits(List<Document> vectorDocs, RetrievalFilter filter) {
        try {
            RetrievalFilter f = filter == null ? RetrievalFilter.NONE : filter;
            Map<String, Knowledge> kidMap = chunkLoader.loadKnowledgeBatch(vectorDocs);
            Eligibility eligible = loadEligibleDocIdsOfHits(vectorDocs, List.of(), kidMap, null, f);
            int n = 0;
            for (Document d : vectorDocs) {
                Knowledge k = kidMap.get(String.valueOf(d.getId()));
                String docId = k != null && k.getDocId() != null ? String.valueOf(k.getDocId()) : metadataDocId(d);
                // docId 为空 = 手动知识块：无文档级条件时计为有效，否则剔除
                if (docId == null || docId.isBlank()) {
                    if (!f.requiresDocument()){ n++; }
                } else if (eligible.docIds().contains(docId)) {
                    n++;
                }
            }
            return n;
        } catch (Exception e) {
            // 计数失败不进补采（保持初召回）——补采是优化不是安全手段
            log.debug("[RAG] 权限补采跳过：可见性计数失败 {}", e.getMessage());
            return 0;
        }
    }





    /**
     * 编译检索过滤表达式并下推到向量索引（检索时过滤）：库门 + 可选的高选择性文档范围。
     *
     * <p><b>文档级 ACL 不下推</b>：它依赖「未配置共享=跟随库」这种 DB 状态规则，索引层无法表达，
     * 改由 {@link #loadEligibleDocIdsOfHits} 在检索后按命中块实时判定（晚绑定）。
     * 库级满足下推三前提——集合小（几十个库）、每次实时算（无陈旧问题）、能整库挡掉召回。
     *
     * <p><b>为什么元数据过滤的 docId 可以下推</b>：它不是权限快照，而是本次查询按 MySQL 现算的
     * 命中文档集合；只在 ≤256 条时拼进表达式（见
     * {@link #resolvePushdownDocIds}），条件宽松时不拼，避免把几千个 id 塞进 RediSearch 查询。
     *
     * <p><b>「检索时过滤」与「检索后过滤」的差别</b>：
     * <ul>
     *   <li><b>检索后过滤</b>：先无差别召回 topK，再在 Java 里逐条判可见性并剔除
     *       ——<b>不可见文档照样占掉 topK 名额</b>。topK=15 若 12 条是别人的私有文档，
     *       本用户只剩 3 条可用，召回率被 ACL 悄悄吃掉；</li>
     *   <li><b>检索时过滤</b>（库级）：把「可见库 IN(...)」作为 RediSearch filter 下推，
     *       无权库的文档<b>在 KNN 之前</b>就被排除，topK 名额不被整库浪费。</li>
     * </ul>
     *
     * <p><b>残留代价（已知，接受）</b>：文档级 ACL 仍不享有下推，同一个库内的私有文档会占掉
     * topK 名额；补采机制按保留率放大一次，把名额损失压到可接受范围。
     *
     * <p><b>库门与请求范围的交集</b>：kbIds（智能体/工具绑定的库范围）比可见库集合更窄时，
     * 取交集才是本次真正要搜的库——只按可见库过滤会忽略范围收窄（虽不越权，但白搜了无权无关的库）。
     *
     * <p><b>安全方向</b>：可见库为空（当前用户一个库都读不了）→ 构造永假表达式（查不到任何东西），
     * <b>而不是省略过滤</b>。省略等于对全库放开，是最危险的写法。
     *
     * @return filter 表达式；无法确定可见库时返回 null（退回无过滤检索 + 事后过滤兜底）
     */
    public String buildAclFilter(java.util.Collection<String> kbIds, Set<String> pushdownDocIds,
                                  HybridRetrievalService.RetrievalDiag diag) {
        try {
            Set<String> visibleKbIds = loadVisibleKbIds();
            if (visibleKbIds == null) {
                // 库可见性查询失败：不猜、不放行，退回不下的检索（文档级晚绑定过滤仍会拦住越权）
                if (diag != null){ diag.aclPushdownFailed("可见库集合查询失败"); }
                return null;
            }
            if (kbIds != null && !kbIds.isEmpty()) {
                visibleKbIds.retainAll(kbIds);
            }
            String kbGate = documentAclTags.buildKbGateExpression(visibleKbIds);
            if (pushdownDocIds == null){ return kbGate; }
            String docGate = DocumentAclTags.buildTagInExpression(
                    DocumentAclTags.FIELD_DOC_ID, new LinkedHashSet<>(pushdownDocIds));
            if (docGate == null){ return kbGate; }
            return kbGate == null ? docGate : kbGate + " AND " + docGate;
        } catch (Exception e) {
            if (diag != null){ diag.aclPushdownFailed(e.getMessage()); }
            log.warn("[FAIL-LOUD] 编译库门过滤条件失败，本次退回无下推检索（文档级过滤仍生效）: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 当前用户可读的知识库 id 集合（<b>库门下推的唯一来源，每次实时计算</b>）。
     *
     * <p><b>为什么库级能下推而文档级不能</b>：库集合是几十量级、每轮实时算（<b>无陈旧问题</b>），
     * 且能整库挡掉召回；文档恒跟随所属库，库门即全部判定。
     *
     * <p><b>查库表而非文档表</b>：库数量是几十量级，文档表会随使用持续增长。
     *
     * @return 可见库 id 集合；查询失败返回 null（调用方据此退回无下推，<b>不返回空集</b>——
     *         空集会被编译成「什么都搜不到」，把一次 DB 抖动变成全量召回失败）
     */
    public Set<String> loadVisibleKbIds() {
        try {
            ResourceVisibilityService.Principal p = ResourceVisibilityService.Principal.current();
            Set<String> visible = new LinkedHashSet<>();
            for (com.wenqu.ai.model.KnowledgeBase kb : knowledgeBaseService.list()) {
                // 消费侧库门：官方内置库（手册）登录即可读；其余谁建归谁
                if (resourceVisibilityService.canReadBuiltinKb(p, kb.getBuiltin(), kb.getCreatedBy())) {
                    visible.add(kb.getId());
                }
            }
            // 内置手册库是 tenant_id=default 的平台全局行，list() 在租户视图里查不到它；
            // 若不显式并入，库门下推会把手册库挡在检索之外（非 default 租户助手搜不到官手册）。
            // builtinKb() 已按平台视图读取，这里并入即恢复「登录即可读」的既定口径。
            com.wenqu.ai.model.KnowledgeBase manual = knowledgeBaseService.builtinKb();
            // 未同步的官方空壳（无向量模型绑定）不并入可见集：库里没有可检索文档
            if (manual != null && manual.getId() != null
                    && manual.getEmbeddingRef() != null && !manual.getEmbeddingRef().isBlank()) {
                visible.add(manual.getId());
            }
            return visible;
        } catch (Exception e) {
            log.error("[FAIL-LOUD] 查询可见知识库失败: {}", e.getMessage());
            return null;
        }
    }

    /**
     * <b>检索期可见范围判定（晚绑定，唯一入口）</b>：返回<b>本轮命中块涉及</b>的文档里，当前用户可见的 docId 集合。
     *
     * <p><b>为什么是「按命中块查」而不是「全表算不可见集」</b>：
     * 若每问一次都 {@code selectList} 全表 {@code c_ai_document}（无 WHERE）并逐行解析
     * 权限配置，文档量涨上去就是硬伤；更本质的问题是它与「写入侧把 ACL 烘焙进向量
     * metadata」并存，<b>同一份权限被两处各解析一次</b>，口径易漂移。
     * <p>这里只查本轮命中的那些文档（向量路 metadata + 关键词路 docId 合并去重），
     * 走主键索引、亚毫秒级。
     *
     * <p><b>两级判定，与管理接口同源</b>（全部走 {@link ResourceVisibilityService}，判定逻辑只此一处）：
     * 文档可见 = 所属库可读（共享功能移除后文档恒跟随所属库，库门即唯一文档级判定）。
     *
     * <p><b>异常时的取向</b>：查询失败返回<b>空集</b>（=什么都不可见）而非放行全部。
     * 取舍，理由是<b>权限判定失败应当 fail-closed</b>：
     * 放行全部等于把一次 DB 抖动变成越权，而空集最坏只是「检索不到、报个错」。
     * 用户重试或运维介入即可恢复，不会泄露内容。
     */
    public Eligibility loadEligibleDocIdsOfHits(List<Document> vectorDocs, List<Knowledge> kwDocs,
                                                 Map<String, Knowledge> kidMap,
                                                 Map<String, String> docKbOut,
                                                 RetrievalFilter filter) {
        RetrievalFilter f = filter == null ? RetrievalFilter.NONE : filter;
        Set<String> hitDocIds = collectHitDocIds(vectorDocs, kwDocs, kidMap);
        if (hitDocIds.isEmpty()){ return new Eligibility(Set.of(), 0); }
        try {
            // 平台视图载回命中文档：官方手册文档是 tenant_id=default，常规租户视图会漏掉它们，
            // 导致手册块在可见性复核里被当成「文档不存在」剔除。此处只取元数据，库级可见性由
            // loadVisibleKbIds()（已并入内置库）+ canReadBuiltinKb 判定，不放宽权限。
            List<AiDocument> docs = TenantContext.asPlatform(() -> documentMapper.selectBatchIds(hitDocIds));
            Set<String> visibleKbIds = loadVisibleKbIds();
            if (visibleKbIds == null) {
                log.error("[FAIL-LOUD] 可见库集合查询失败，本轮按「全部不可见」处理（fail-closed）");
                return new Eligibility(Set.of(), 0);
            }
            return judgeDocs(docs, visibleKbIds, f, docKbOut);
        } catch (Exception e) {
            // fail-closed：判定失败时不可见，而不是放行（见方法注释）
            log.error("[FAIL-LOUD] 查询命中文档可见范围失败，本轮按「全部不可见」处理: {}", e.getMessage());
            return new Eligibility(Set.of(), 0);
        }
    }

    /** 汇总本轮命中涉及的 docId：向量路优先取块表（权威），取不到再退 metadata。 */
    private Set<String> collectHitDocIds(List<Document> vectorDocs, List<Knowledge> kwDocs,
                                         Map<String, Knowledge> kidMap) {
        Set<String> hitDocIds = new LinkedHashSet<>();
        for (Document d : vectorDocs == null ? List.<Document>of() : vectorDocs) {
            Knowledge k = kidMap == null ? null : kidMap.get(String.valueOf(d.getId()));
            String docId = k != null && k.getDocId() != null ? String.valueOf(k.getDocId()) : metadataDocId(d);
            if (docId != null && !docId.isBlank()){ hitDocIds.add(docId); }
        }
        for (Knowledge k : kwDocs == null ? List.<Knowledge>of() : kwDocs) {
            if (k.getDocId() != null && !String.valueOf(k.getDocId()).isBlank()) {
                hitDocIds.add(String.valueOf(k.getDocId()));
            }
        }
        return hitDocIds;
    }

    /** 在同一批命中文档行上判「库可见 + 元数据条件」，顺手回填 docId→kbId。 */
    private Eligibility judgeDocs(List<AiDocument> docs, Set<String> visibleKbIds,
                                  RetrievalFilter f, Map<String, String> docKbOut) {
        Set<String> eligible = new LinkedHashSet<>();
        int metaRejected = 0;
        for (AiDocument d : docs) {
            if (d == null){ continue; }
            String kbId = d.getKbId();
            // 顺手带回 docId→kbId：关键词命中只有 docId，融合时要按库取权重；手工块无文档行、取不到即走全局
            if (docKbOut != null && kbId != null && !kbId.isBlank()) {
                docKbOut.put(String.valueOf(d.getId()), kbId);
            }
            // 未挂任何库的文档（kbId 空）按默认库判定（kb_id 空=默认库语义，与管理接口一致）
            if (!(kbId == null || kbId.isBlank() || visibleKbIds.contains(kbId))){ continue; }
            if (f.accepts(d, kbId)) {
                eligible.add(String.valueOf(d.getId()));
            } else {
                metaRejected++;
            }
        }
        return new Eligibility(eligible, metaRejected);
    }

    public static String metadataDocId(Document doc) {
        Object v = doc.getMetadata().get("docId");
        return v == null ? null : String.valueOf(v);
    }




    /**
     * 按元数据条件取命中文档 id（最多 limit 条，用于判断是否能精确下推）。
     * <p>查询失败返回 null（不下推，也不放行）——最终资格判定仍按命中文档逐条过滤，安全方向不变。
     */
    public Set<String> queryEligibleDocIds(RetrievalFilter f, int limit) {
        try {
            LambdaQueryWrapper<AiDocument> w = new LambdaQueryWrapper<>();
            w.select(AiDocument::getId)
                    .eq(AiDocument::getDeleted, 0)
                    .eq(AiDocument::getStatus, 0);
            if (f.kbIds() != null && !f.kbIds().isEmpty()){ w.in(AiDocument::getKbId, f.kbIds()); }
            if (f.tags() != null && !f.tags().isEmpty()) {
                w.and(q -> {
                    int i = 0;
                    for (String tag : f.tags()) {
                        String pattern = tagLikePattern(tag);
                        if (i++ == 0) {
                            q.apply(TAG_MATCH_SQL, pattern);
                        } else {
                            q.or().apply(TAG_MATCH_SQL, pattern);
                        }
                    }
                });
            }
            if (f.fileTypes() != null && !f.fileTypes().isEmpty()){ w.in(AiDocument::getFileType, f.fileTypes()); }
            if (f.updatedAfter() != null){ w.ge(AiDocument::getUpdateTime, f.updatedAfter()); }
            if (f.updatedBefore() != null){ w.lt(AiDocument::getUpdateTime, f.updatedBefore()); }
            if (f.createdBy() != null){ w.eq(AiDocument::getCreatedBy, f.createdBy()); }
            w.last("LIMIT " + Math.max(1, limit));
            return documentMapper.selectList(w).stream()
                    .map(AiDocument::getId).filter(java.util.Objects::nonNull)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
        } catch (Exception e) {
            log.warn("[RAG] 元数据过滤解析文档范围失败，本次不下推（仍由资格判定过滤）: {}", e.getMessage());
            return null;
        }
    }

    /** 不可召回文档 id（委托 {@link KnowledgeChunkLoader}，两条召回路径同口径）。 */
    public Set<String> loadNonRetrievableDocIds(Map<String, Knowledge> kidMap) {
        return chunkLoader.loadNonRetrievableDocIds(kidMap);
    }

    /** 批量载回向量命中的知识块（委托 {@link KnowledgeChunkLoader}，含 QA/子块附加索引解析）。 */
    public Map<String,
        Knowledge> loadKnowledgeBatch(java.util.List<org.springframework.ai.document.Document> vectorDocs) {
        return chunkLoader.loadKnowledgeBatch(vectorDocs);
    }
}
