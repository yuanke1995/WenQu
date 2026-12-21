package com.wenqu.ai.service.knowledge;

import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.Knowledge;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import com.wenqu.ai.service.document.DocumentAclTags;
import com.wenqu.ai.service.document.DocumentVectorOps;

/**
 * 单知识块的向量化入库（供手动新增知识块复用）：写入向量库 + 回写 vector_id + 同步关键词索引。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KnowledgeChunkIndexer {

    private final KnowledgeMapper knowledgeMapper;
    private final DocumentAclTags documentAclTags;
    private final KeywordIndexService keywordIndexService;

    /**
     * 单知识块向量化并入库；embedding 失败降级返回 false，不阻断入库。
     * 成功后回写 vector_id = knowledgeId（与文档解析链路一致）。
     */
    public boolean embedAndStore(DocumentVectorOps owner, Knowledge k, String content) {
        try {
            owner.storeOf(k.getDocId()).add(List.of(KnowledgeVectorDocs.single(k, content, documentAclTags)));
            k.setVectorId(k.getId());
            knowledgeMapper.updateById(k);
            keywordIndexService.indexChunks(List.of(k)); // 关键词索引同步（best-effort）
            return true;
        } catch (Exception e) {
            log.warn("知识块向量化失败 id={}: {}", k.getId(), e.getMessage());
            return false;
        }
    }
}
