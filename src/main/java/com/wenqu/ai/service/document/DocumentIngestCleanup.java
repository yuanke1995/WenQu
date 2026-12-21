package com.wenqu.ai.service.document;

import java.util.List;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Service;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.service.knowledge.KeywordIndexService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 解析中途停止时的补偿清理：删已写向量 + MySQL 元数据 + 图片目录（文档已被删除，不恢复状态）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentIngestCleanup {

    private final KnowledgeMapper knowledgeMapper;
    private final KeywordIndexService keywordIndexService;
    private final DocumentFileStore fileStore;
    private final DocumentVectorOps vectorOps;

    public void cleanupPartial(String docId, List<Document> aiDocs) {
        log.info("[{}] 解析过程中文档已被删除，停止解析并清理本次产物", docId);
        try {
            List<String> vectorIds = aiDocs.stream().map(Document::getId).toList();
            if (!vectorIds.isEmpty()){ vectorOps.storeOf(docId).delete(vectorIds); }
        } catch (Exception e) {
            log.warn("[{}] 补偿删除向量失败: {}", docId, e.getMessage());
        }
        // QA/子块同步清理：本次解析期生成的附加索引随删除一并清理
        vectorOps.deleteExtrasByDoc(docId);
        knowledgeMapper.delete(new LambdaQueryWrapper<Knowledge>().eq(Knowledge::getDocId, docId));
        keywordIndexService.deleteByDoc(docId); // 关键词索引同步（best-effort）
        fileStore.cleanupImages(docId);
    }
}
