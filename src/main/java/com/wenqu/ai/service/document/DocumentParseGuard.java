package com.wenqu.ai.service.document;

import com.wenqu.ai.mapper.AiDocumentMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 解析删除感知：检查文档是否仍存活，已删除则清理本次产物。
 */
@Component
@RequiredArgsConstructor
class DocumentParseGuard {

    private final AiDocumentMapper documentMapper;
    private final DocumentParseState parseState;
    private final DocumentIngestService ingestService;

    boolean ensureAlive(String docId, List<Document> aiDocs) {
        if (isDocAlive(docId)) {
            return true;
        }
        ingestService.cleanupPartial(docId, aiDocs);
        return false;
    }

    /**
     * 删除感知：内存删除标志优先（delete() 立即置位）；兜底查 DB（物理删除后 selectById 为 null）
     */
    boolean isDocAlive(String docId) {
        if (parseState.isDeleted(docId)) {
            return false;
        }
        return documentMapper.selectById(docId) != null;
    }
}
