package com.wenqu.ai.agentx.turn;

import java.util.List;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.Knowledge;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * @ 文档正文解析：按块序拼回生效中文档的正文，供本轮上下文装配注入。
 */
@Slf4j
@RequiredArgsConstructor
final class MentionDocResolver {

    private final AiDocumentMapper documentMapper;
    private final KnowledgeMapper knowledgeMapper;

    /**
     * 单份 @ 文档的正文（按块序拼回）；文档不在生效态或取不到时返回 null，由装配层如实说明。
     * 块级只过滤停用块（status=1，与检索同一判据），文档删没删看文档行本身。
     */
    String contentOf(String docId) {
        if (docId == null || docId.isBlank()){ return null; }
        try {
            AiDocument doc = documentMapper.selectById(docId);
            if (doc == null || (doc.getDeleted() != null && doc.getDeleted() != 0)
                    || doc.getStatus() == null || doc.getStatus() != 0) {
                return null;
            }
            List<Knowledge> chunks = knowledgeMapper.selectList(
                    new LambdaQueryWrapper<Knowledge>()
                            .eq(Knowledge::getDocId, docId)
                            .ne(Knowledge::getStatus, 1)
                            .orderByAsc(Knowledge::getChunkIndex));
            StringBuilder body = new StringBuilder();
            for (Knowledge c : chunks) {
                if (c.getContent() == null || c.getContent().isBlank()){ continue; }
                if (body.length() > 0){ body.append("\n\n"); }
                body.append(c.getContent());
            }
            return body.length() == 0 ? null : body.toString();
        } catch (Exception e) {
            log.warn("[MENTION] @ 文档正文装配失败 docId={}: {}", docId, e.toString());
            return null;
        }
    }
}
