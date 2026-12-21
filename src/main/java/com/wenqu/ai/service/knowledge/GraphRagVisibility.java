package com.wenqu.ai.service.knowledge;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.util.RequestUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import com.wenqu.ai.service.retrieval.RetrievalFilter;

/**
 * GraphRAG 检索扩展的权限判定协作者：当前身份可见知识库集合与扩展候选块文档级可见性（fail-closed）。
 *
 * <p>从 {@link GraphRagService} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Component
public class GraphRagVisibility {

    private static final Logger LOG = LoggerFactory.getLogger(GraphRagService.class);

    private final KnowledgeBaseMapper kbMapper;
    private final AiDocumentMapper docMapper;
    /** 检索扩展的权限判定（库级可见 + 文档级跟随库）：扩展块与主检索命中走同一套门，缺了就是越权入口 */
    private final ResourceVisibilityService visibility;

    public GraphRagVisibility(KnowledgeBaseMapper kbMapper, AiDocumentMapper docMapper,
                              ResourceVisibilityService visibility) {
        this.kbMapper = kbMapper;
        this.docMapper = docMapper;
        this.visibility = visibility;
    }

    /**
     * 当前身份可见的知识库集合（判定与 {@code HybridRetrievalService#loadVisibleKbIds} 同一来源）。
     *
     * @return null = 判不了（查询失败）——调用方据此放弃本轮扩展；扩展是锦上添花，
     *         判不了就一朵不锦，绝不拿「全当可见」赌
     */
    Set<String> visibleKbIdsOf() {
        try {
            ResourceVisibilityService.Principal p = new ResourceVisibilityService.Principal(
                    RequestUser.uid(), RequestUser.departmentId(), RequestUser.role());
            Set<String> visible = new HashSet<>();
            for (KnowledgeBase kb : kbMapper.selectList(null)) {
                // 消费侧库门：官方内置库（手册）登录即可读；其余谁建归谁
                if (visibility.canReadBuiltinKb(p, kb.getBuiltin(), kb.getCreatedBy())) {
                    visible.add(kb.getId());
                }
            }
            return visible;
        } catch (Exception e) {
            LOG.error("[FAIL-LOUD] 图扩展查询可见知识库失败，本轮扩展放弃: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 扩展候选块涉及的文档里，本轮用户可见且生效中的 docId → 所属库 kbId 映射。
     * 生效判据与主检索 {@code loadNonRetrievableDocIds} 同口径（status=0 且未删——弃用 1/解析中 2/
     * 解析失败 3 的块不复活）；可见判据与主检索晚绑定过滤同源（文档恒跟随所属库，库门即判定）。
     * 手动知识块（docId 空）不在文档管辖内，调用方按主检索同一口径直接放行。
     * <p>带回 kbId 是为了让扩展块与主检索命中同一口径取库级参数（分域门/重排收敛/引用归属）。
     */
    Map<String, String> allowedDocKbOf(Collection<Knowledge> chunks, RetrievalFilter filter) {
        RetrievalFilter f = filter == null ? RetrievalFilter.NONE : filter;
        Set<String> docIds = chunks.stream()
                .map(Knowledge::getDocId)
                .filter(id -> id != null && !String.valueOf(id).isBlank())
                .map(String::valueOf)
                .collect(Collectors.toSet());
        if (docIds.isEmpty()){ return Map.of(); }
        try {
            ResourceVisibilityService.Principal p = new ResourceVisibilityService.Principal(
                    RequestUser.uid(), RequestUser.departmentId(), RequestUser.role());
            Map<String, String> allowed = new HashMap<>();
            for (AiDocument d : docMapper.selectList(new LambdaQueryWrapper<AiDocument>()
                    .in(AiDocument::getId, docIds))) {
                if (d.getStatus() == null || d.getStatus() != 0){ continue; }
                if (d.getDeleted() != null && d.getDeleted() != 0){ continue; }
                if (!f.accepts(d, d.getKbId())){ continue; }
                allowed.put(String.valueOf(d.getId()), d.getKbId());
            }
            return allowed;
        } catch (Exception e) {
            LOG.error("[FAIL-LOUD] 图扩展文档权限判定失败，候选块全部放弃（fail-closed）: {}", e.getMessage());
            return Map.of();
        }
    }
}
