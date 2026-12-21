package com.wenqu.ai.service.knowledge;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import com.wenqu.ai.service.document.ChildChunkService;

/**
 * 附加索引（QA / 子块）向量的清理、恢复与迁移。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KnowledgeExtrasIndex {

    private final QaIndexService qaIndexService;
    private final ChildChunkService childChunkService;

    /** 按来源块清理附加索引：向量 + 行（QA 与子块两套都处理；best-effort，失败告警不阻断主流程） */
    public void deleteByKnowledge(List<String> knowledgeIds, String docId,
                           Function<String, VectorStore> storeResolver) {
        if (knowledgeIds == null || knowledgeIds.isEmpty()){ return; }
        try {
            List<String> vecIds = new ArrayList<>(qaIndexService.vectorIdsByKnowledge(knowledgeIds));
            vecIds.addAll(childChunkService.vectorIdsByKnowledge(knowledgeIds));
            if (!vecIds.isEmpty()) {
                try {
                    storeResolver.apply(docId).delete(vecIds);
                } catch (Exception e) {
                    log.warn("清理附加索引向量失败（{} 个，残留可重解析清理）: {}", vecIds.size(), e.getMessage());
                }
            }
        } catch (Exception e) {
            log.warn("读取附加索引向量失败: {}", e.getMessage());
        }
        try {
            qaIndexService.deleteByKnowledgePhysical(knowledgeIds);
        } catch (Exception e) {
            log.warn("删除 QA 行失败: {}", e.getMessage());
        }
        try {
            childChunkService.deleteByKnowledgePhysical(knowledgeIds);
        } catch (Exception e) {
            log.warn("删除子块行失败: {}", e.getMessage());
        }
    }

    /** 按文档清理附加索引（删除文档/回滚/解析中断补偿用） */
    public void deleteByDoc(String docId, Function<String, VectorStore> storeResolver) {
        if (docId == null || docId.isBlank()){ return; }
        try {
            List<String> vecIds = new ArrayList<>(qaIndexService.vectorIdsByDoc(docId));
            vecIds.addAll(childChunkService.vectorIdsByDoc(docId));
            if (!vecIds.isEmpty()) {
                try {
                    storeResolver.apply(docId).delete(vecIds);
                } catch (Exception e) {
                    log.warn("清理文档附加索引向量失败（{} 个）: {}", vecIds.size(), e.getMessage());
                }
            }
        } catch (Exception e) {
            log.warn("读取文档附加索引向量失败: {}", e.getMessage());
        }
        try {
            qaIndexService.deleteByDocPhysical(docId);
        } catch (Exception e) {
            log.warn("删除文档 QA 行失败: {}", e.getMessage());
        }
        try {
            childChunkService.deleteByDocPhysical(docId);
        } catch (Exception e) {
            log.warn("删除文档子块行失败: {}", e.getMessage());
        }
    }

    /** 附加索引向量按（新）向量库恢复：QA 从问法行、子块从切片行（不调 LLM；失败可重解析补齐） */
    public void reembed(List<String> docIds, VectorStore target) {
        try {
            int qaOk = qaIndexService.reembedForDocs(docIds, target);
            if (qaOk > 0){ log.info("[Reembed] QA 向量恢复 {} 条", qaOk); }
        } catch (Exception e) {
            log.warn("[FAIL-LOUD] QA 向量恢复失败（可重解析补齐）: {}", e.getMessage());
        }
        try {
            int childOk = childChunkService.reembedForDocs(docIds, target);
            if (childOk > 0){ log.info("[Reembed] 子块向量恢复 {} 条", childOk); }
        } catch (Exception e) {
            log.warn("[FAIL-LOUD] 子块向量恢复失败（可重解析补齐）: {}", e.getMessage());
        }
    }

    /** 跨库迁移时把附加索引向量从旧库删掉并在新库恢复（失败告警，可重解析补齐） */
    public void migrateExtras(String docId, VectorStore from, VectorStore to) {
        try {
            List<String> extras = new ArrayList<>(qaIndexService.vectorIdsByDoc(docId));
            extras.addAll(childChunkService.vectorIdsByDoc(docId));
            if (!extras.isEmpty()){ from.delete(extras); }
          reembed(List.of(docId), to);
        } catch (Exception e) {
            log.warn("[DOC-MIGRATE] 文档 {} 附加索引向量迁移失败（可重解析补齐）: {}", docId, e.getMessage());
        }
    }
}
