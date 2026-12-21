package com.wenqu.ai.service.document;

import com.wenqu.ai.model.Knowledge;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Component;

import java.util.List;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.knowledge.QaIndexService;

/**
 * 回滚后的 QA / 子块附加索引重建：块内容已变化（且块 id 可能换），旧索引全量作废后按回滚内容重建。
 * 失败仅告警不抛错（best-effort，可在重解析时补齐）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DocumentRollbackExtraIndexer {

    private final QaIndexService qaIndexService;
    private final ChildChunkService childChunkService;
    private final ConfigService configService;
    private final DocumentVectorOps vectorOps;

    /** QA / 子块附加索引重建（best-effort） */
    public void rebuildExtras(String docId, List<Knowledge> rebuilt) {
        try {
            vectorOps.deleteExtrasByDoc(docId);
            VectorStore store = vectorOps.storeOf(docId);
            if (configService.getBoolean("parse.qaEnabled", true) && !rebuilt.isEmpty()) {
                qaIndexService.generateForBlocks(docId, rebuilt, store, null, vectorOps.kbOwnerOfDoc(docId));
            }
            if (configService.getBoolean("parse.childEnabled", true) && !rebuilt.isEmpty()) {
                childChunkService.generateForBlocks(docId, rebuilt, store, null);
            }
        } catch (Exception e) {
            log.warn("[{}] 回滚后附加索引重建失败（可在重解析时补齐）: {}", docId, e.getMessage());
        }
    }
}
