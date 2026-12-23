package com.wenqu.ai.service.document;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.AiDocumentVersionMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.AiDocumentVersion;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.service.document.DocumentRollbackBlockBuilder.RollbackBlocks;
import com.wenqu.ai.service.knowledge.KeywordIndexService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 文档版本回滚的执行器：承接 {@link DocumentVersionService#rollback(String, int)} 的快照重建、
 * 向量切换、行级切换与附加索引重建。独立成类是为了把回滚这条最容易出错的高复杂度链路
 * 从版本快照/列表的读写逻辑中分离出来，保持单一职责与明确的阅读边界。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DocumentRollbackExecutor {

    private final AiDocumentMapper documentMapper;
    private final KnowledgeMapper knowledgeMapper;
    private final AiDocumentVersionMapper versionMapper;
    private final KeywordIndexService keywordIndexService;
    private final DocumentMetaCache documentMetaCache;
    private final DocumentRollbackExtraIndexer extraIndexer;
    private final DocumentVectorOps vectorOps;
    private final DocumentRollbackBlockBuilder blockBuilder;
    private final DocumentParseState parseState;
    private final TransactionTemplate transactionTemplate;

    /**
     * 回滚到指定版本：先全量向量化快照内容（用最终 id 直接写入：与当前行同 id 的块自动覆盖旧向量、快照新增 id 落新向量），
     * 嵌入全部成功后再做行级切换（仅删除不在快照中的旧向量与旧行，按快照原 id 重建行 + 关键词索引）。
     * <p>
     * 相比"先物理清空再重建"：嵌入（外部模型调用，失败主因）失败时当前内容分毫未动，并按现存量行恢复向量；
     * 切换段全部为本地幂等操作，即使失败重试即可，不再出现"回滚到一半把当前可用内容毁掉"。
     * 已知边界：嵌入阶段同 id 向量已被快照内容覆盖，切换完成前对该文档的并发检索可能短暂命中快照语义
     * （行内容仍是旧版本），窗口仅限本方法执行期间。
     */
    public void rollback(String docId, int version) {
        AiDocument doc = documentMapper.selectById(docId);
        if (doc == null){ throw new BizException("文档不存在"); }
        if (doc.getStatus() != null && doc.getStatus() == 2){ throw new BizException("文档解析中，暂不可回滚"); }

        AiDocumentVersion v = versionMapper.selectOne(
                new LambdaQueryWrapper<AiDocumentVersion>()
                        .eq(AiDocumentVersion::getDocId, docId)
                        .eq(AiDocumentVersion::getVersion, version));
        if (v == null){ throw new BizException("目标版本不存在"); }

        // 1. 构建快照块（仅内存，不落库不动向量；复用原 id 保持历史引用可溯源）
        RollbackBlocks blocks = blockBuilder.build(docId, v.getSnapshotJson());

        // 2. 先向量化（最终 id 直接写入）。任一批重试一次后仍失败 → 恢复原向量并抛错，当前内容保持可用
        vectorizeSnapshot(docId, blocks.aiDocs);

        // 3+4. 行级切换与文档/版本更新必须在同一事务：中途失败不能留下「旧行删了、新行没插全」的半成品
        List<Knowledge> currentRows = knowledgeMapper.selectList(
                new LambdaQueryWrapper<Knowledge>().eq(Knowledge::getDocId, docId));
        transactionTemplate.executeWithoutResult(status -> {
            switchRows(docId, blocks.rebuilt, currentRows);
            updateDocumentAndVersions(docId, doc, version, blocks.snapshotSize);
        });
        keywordIndexService.indexChunks(blocks.rebuilt); // 关键词索引同步：写入重建块（best-effort）

        // QA/子块附加索引重建：回滚后块内容变了（且块 id 可能换），旧索引全量作废按回滚后内容重建
        extraIndexer.rebuildExtras(docId, blocks.rebuilt);
        log.info("[{}] 回滚到 v{} 完成: {} chunks", docId, version, blocks.snapshotSize);
    }

    /** 分批向量化快照内容；任一批重试一次后仍失败 → 恢复原向量并抛错 */
    private void vectorizeSnapshot(String docId, List<Document> aiDocs) {
        if (aiDocs.isEmpty()) {
            return;
        }
        List<Knowledge> currentRows = knowledgeMapper.selectList(
                new LambdaQueryWrapper<Knowledge>().eq(Knowledge::getDocId, docId));
        Set<String> written = new HashSet<>();
        int batchSize = 10;
        for (int i = 0; i < aiDocs.size(); i += batchSize) {
            int end = Math.min(i + batchSize, aiDocs.size());
            List<Document> batch = aiDocs.subList(i, end);
            batch.forEach(d -> written.add(d.getId()));
            storeBatchWithRetry(new BatchWrite(docId, batch, i, end, currentRows, written));
        }
    }

    /** 单批向量写入的上下文。 */
    private record BatchWrite(String docId, List<Document> batch, int fromIndex, int endIndex,
                              List<Knowledge> currentRows, Set<String> written) {
    }

    /** 单批写入向量，失败重试一次，仍失败则恢复原向量并抛业务异常 */
    private void storeBatchWithRetry(BatchWrite write) {
        String docId = write.docId();
        List<Document> batch = write.batch();
        int i = write.fromIndex();
        int end = write.endIndex();
        List<Knowledge> currentRows = write.currentRows();
        Set<String> written = write.written();
        try {
            vectorOps.storeOf(docId).add(batch);
        } catch (Exception e) {
            log.warn("[{}] 回滚向量化失败 {}-{}，重试一次: {}", docId, i + 1, end, e.getMessage());
            try {
                vectorOps.storeOf(docId).add(batch);
            } catch (Exception e2) {
                log.error("[{}] 回滚向量化重试仍失败 {}-{}: {}", docId, i + 1, end, e2.getMessage());
                restoreVectorsAfterRollbackFail(docId, currentRows, written);
                throw new BizException("回滚向量化失败，已恢复原文档内容与向量，请稍后重试");
            }
        }
    }

    /** 行级切换：删不在快照中的旧向量与旧行 → 按快照原 id 重建行 → 关键词索引 */
    private void switchRows(String docId, List<Knowledge> rebuilt, List<Knowledge> currentRows) {
        Set<String> keepIds = rebuilt.stream().map(Knowledge::getId)
            .collect(Collectors.toSet());
        List<String> staleVectorIds = currentRows.stream().map(Knowledge::getVectorId)
                .filter(id -> id != null && !id.isBlank() && !keepIds.contains(id))
                .toList();
        if (!staleVectorIds.isEmpty()) {
            try {
                vectorOps.storeOf(docId).delete(staleVectorIds);
            } catch (Exception e) {
                log.error("[FAIL-LOUD] [{}] 回滚删除多余向量失败（需重解析/重建该文档补齐）: {}",
                        docId, e.getMessage());
            }
        }
        knowledgeMapper.physicalDeleteByDocId(docId);
        keywordIndexService.deleteByDoc(docId); // 关键词索引同步：清空该文档旧块（best-effort）
        for (Knowledge k : rebuilt) {
            knowledgeMapper.insert(k);
        }
    }

    /** 更新文档状态并清理较新版本行 */
    private void updateDocumentAndVersions(String docId, AiDocument doc, int version, int chunkCount) {
        doc.setChunkCount(chunkCount);
        doc.setVersion(version);
        doc.setStatus(0);
        doc.setFailReason(null);
        // 只写该写的列：全列 updateById + NOT_NULL 策略会让 failReason=null 被跳过，旧失败原因残留
        documentMapper.update(null, new LambdaUpdateWrapper<AiDocument>()
                .eq(AiDocument::getId, docId)
                .set(AiDocument::getChunkCount, chunkCount)
                .set(AiDocument::getVersion, version)
                .set(AiDocument::getStatus, 0)
                .set(AiDocument::getFailReason, null));
        versionMapper.delete(new LambdaQueryWrapper<AiDocumentVersion>()
                .eq(AiDocumentVersion::getDocId, docId)
                .gt(AiDocumentVersion::getVersion, version));
        documentMetaCache.invalidate(docId);
    }

    /**
     * 回滚向量化失败后的恢复：删除本阶段写入的向量（含同 id 覆盖的旧向量与快照新增的孤儿向量），
     * 再按当前 MySQL 行内容重新向量化——embedding 为瞬时故障时可自愈；仍失败时该文档仅关键词可召回
     * （行与状态均保持原样，重试回滚或重新解析即可恢复向量），不再出现"回滚失败连带当前内容丢失"。
     */
    private void restoreVectorsAfterRollbackFail(String docId, List<Knowledge> currentRows,
        Set<String> writtenIds) {
        try {
            List<String> rowVectorIds = currentRows.stream().map(Knowledge::getVectorId)
                    .filter(id -> id != null && !id.isBlank()).toList();
            Set<String> rowIdSet = currentRows.stream().map(Knowledge::getId)
                    .collect(Collectors.toSet());
            List<String> orphanIds = writtenIds.stream().filter(id -> !rowIdSet.contains(id)).toList();
            List<String> toDelete = java.util.stream.Stream.concat(rowVectorIds.stream(), orphanIds.stream())
                    .toList();
            if (!toDelete.isEmpty()) {
                vectorOps.storeOf(docId).delete(toDelete);
            }
        } catch (Exception e) {
            log.warn("[{}] 回滚失败后清理向量异常: {}", docId, e.getMessage());
        }
        // 按当前行内容恢复向量（逐行 best-effort；行内容始终在库中，缺向量可稍后重解析补齐）
        for (Knowledge k : currentRows) {
            vectorOps.embedAndStore(k, k.getContent());
        }
        parseState.update(docId, 0, "回滚向量化失败，原内容与向量已恢复，请稍后重试");
    }
}
