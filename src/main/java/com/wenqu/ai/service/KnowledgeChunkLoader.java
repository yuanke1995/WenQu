package com.wenqu.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeChildMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.mapper.KnowledgeQaMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.model.KnowledgeChild;
import com.wenqu.ai.model.KnowledgeQa;
import com.wenqu.ai.util.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 知识块正文的批量载回（从 {@link RetrievalEligibilityService} 抽出的只读协作者）。
 *
 * <p>向量命中的 id 不一定是块 id：QA 问法 / 父子子块各有附加索引，这里把非块 id 解析回来源块行。
 * 平台视图读取（官方手册块 tenant_id=default 也读得到），失败按空表降级、绝不静默放行越权内容。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeChunkLoader {

    private final KnowledgeMapper knowledgeMapper;
    private final AiDocumentMapper documentMapper;
    private final KnowledgeQaMapper knowledgeQaMapper;
    private final KnowledgeChildMapper knowledgeChildMapper;

    /**
     * 批量加载向量命中的知识块（一次 selectBatchIds，替代逐条 selectById；失败返回空 Map 走原降级）。
     * QA 增强：未命中的 id 查问答对表解析回来源块（vector id = qa.id；元数据可能被 RedisVectorStore
     * 丢弃，以表为准不依赖 metadata）
     */
    public Map<String, Knowledge> loadKnowledgeBatch(List<Document> vectorDocs) {
        if (vectorDocs == null || vectorDocs.isEmpty()){ return Map.of(); }
        List<String> ids = vectorDocs.stream()
                .map(d -> String.valueOf(d.getId()))
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList();
        if (ids.isEmpty()){ return Map.of(); }
        try {
            // 平台视图载回：向量命中已过库门，官方手册块是 tenant_id=default，需跨租户载回正文
            Map<String, Knowledge> out = loadByIds(ids);
            // 附加索引命中解析：块表查不到的 id → QA 问法表（qa.id）/ 子块表（child.id）→ 来源块行
            List<String> missing = ids.stream().filter(id -> !out.containsKey(id)).toList();
            if (!missing.isEmpty()) {
                resolveAugmentedHits(missing, out);
            }
            return out;
        } catch (Exception e) {
            log.warn("批量加载知识块元数据失败: {}", e.getMessage());
            return Map.of();
        }
    }

    /** 按块 id 批量载回正文（平台视图：官方手册块 tenant_id=default 也读得到）。 */
    public Map<String, Knowledge> loadByIds(java.util.Collection<String> ids) {
        return TenantContext.asPlatform(() -> knowledgeMapper.selectBatchIds(ids)).stream()
                .collect(Collectors.toMap(k -> String.valueOf(k.getId()), k -> k, (a, b) -> a));
    }

    /**
     * 附加索引命中解析：vector id 不是块 id（QA 问法 / 父子子块），先经两表解析回来源块 id，
     * 再载回块正文并按「附加 id → 来源块」写回 out。
     */
    private void resolveAugmentedHits(List<String> missing, Map<String, Knowledge> out) {
        Set<String> kids = new LinkedHashSet<>();
        for (KnowledgeQa qa : queryQa(missing)) {
            if (qa.getKnowledgeId() != null){ kids.add(qa.getKnowledgeId()); }
        }
        for (KnowledgeChild c : queryChild(missing)) {
            if (c.getKnowledgeId() != null){ kids.add(c.getKnowledgeId()); }
        }
        if (kids.isEmpty()){ return; }
        Map<String, Knowledge> chunkById = loadByIds(kids);
        for (KnowledgeQa qa : queryQa(missing)) {
            Knowledge chunk = chunkById.get(qa.getKnowledgeId());
            if (chunk != null){ out.put(String.valueOf(qa.getId()), chunk); }
        }
        for (KnowledgeChild c : queryChild(missing)) {
            Knowledge chunk = chunkById.get(c.getKnowledgeId());
            if (chunk != null){ out.put(String.valueOf(c.getId()), chunk); }
        }
    }

    /** 查 QA 问法行（失败返回空表并告警，不打断主检索）。 */
    private List<KnowledgeQa> queryQa(List<String> ids) {
        try {
            return knowledgeQaMapper.selectList(new LambdaQueryWrapper<KnowledgeQa>().in(KnowledgeQa::getId, ids));
        } catch (Exception e) {
            log.warn("QA 命中解析失败: {}", e.getMessage());
            return List.of();
        }
    }

    /** 查子块行（失败返回空表并告警，不打断主检索）。 */
    private List<KnowledgeChild> queryChild(List<String> ids) {
        try {
            return knowledgeChildMapper.selectList(new LambdaQueryWrapper<KnowledgeChild>()
                .in(KnowledgeChild::getId, ids));
        } catch (Exception e) {
            log.warn("子块命中解析失败: {}", e.getMessage());
            return List.of();
        }
    }


    /** 平台视图执行自定义 Knowledge 查询（关键词 MySQL 路复用）。 */
    public List<Knowledge> selectKnowledge(com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<Knowledge> wrapper) {
        return TenantContext.asPlatform(() -> knowledgeMapper.selectList(wrapper));
    }

    /**
     * 不可召回文档 id 集合（status<>0：弃用 1 / 解析中 2 / 解析失败 3），两条召回路径语义一致；
     * 重解析 diff 复用保留旧向量、崩溃残留半成品，其向量不应进入上下文。
     */
    public Set<String> loadNonRetrievableDocIds(Map<String, Knowledge> kidMap) {
        Set<String> docIds = kidMap.values().stream()
                .map(Knowledge::getDocId)
                .filter(java.util.Objects::nonNull)
                .map(String::valueOf)
                .filter(id -> !id.isBlank())
                .collect(Collectors.toSet());
        if (docIds.isEmpty()){ return Set.of(); }
        try {
            List<AiDocument> blocked = documentMapper.selectList(
                    new QueryWrapper<AiDocument>()
                            .select("id")
                            .in("id", docIds)
                            .ne("status", 0)
                            .eq("deleted", 0));
            return blocked.stream().map(d -> String.valueOf(d.getId())).collect(Collectors.toSet());
        } catch (Exception e) {
            log.error("[FAIL-LOUD] 查询非生效文档失败，回退内存全量过滤: {}", e.getMessage());
            try {
                List<AiDocument> all = documentMapper.selectList(
                        new QueryWrapper<AiDocument>().select("id", "status").in("id", docIds));
                return all.stream().filter(d -> d.getStatus() != null && d.getStatus() != 0)
                        .map(d -> String.valueOf(d.getId()))
                        .collect(Collectors.toSet());
            } catch (Exception ex) {
                log.error("[FAIL-LOUD] 内存过滤也失败，非生效文档可能进入上下文: {}", ex.getMessage());
                return Set.of();
            }
        }
    }
}
