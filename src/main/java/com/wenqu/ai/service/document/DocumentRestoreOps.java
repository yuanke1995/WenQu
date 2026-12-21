package com.wenqu.ai.service.document;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.util.RequestUser;
import lombok.extern.slf4j.Slf4j;

import java.util.List;

/**
 * 从回收站恢复文档（从 {@link DocumentRecycleService#restore(String)} 抽出）。
 */
@Slf4j
final class DocumentRestoreOps {

    private DocumentRestoreOps() {
    }

    /**
     * 从回收站恢复：校验所在库存活与同名冲突后出站；关键词索引灌回（仅生效文档，
     * 与启停用恢复同口径），向量未动、检索即时可用。
     */
    static void restore(DocumentRecycleService backend, String docId) {
        AiDocument doc = backend.documentMapper().selectRecycledById(docId);
        if (doc == null){ throw new BizException("回收站中没有该文档（可能已被彻底删除）"); }
        String effectiveKb = effectiveKb(backend, doc);
        validateKb(effectiveKb == null ? null : backend.kbMapper().selectById(effectiveKb));
        if (backend.documentMapper().countActiveSameName(effectiveKb, doc.getFileName()) > 0) {
            throw new BizException("已存在同名生效文档（" + doc.getFileName() + "），无法恢复；请先处理同名文档");
        }
        if (backend.documentMapper().restore(docId) == 0) {
            throw new BizException("恢复失败：文档状态已变化，请刷新后重试");
        }
        reindexIfActive(backend, doc, docId);
        backend.documentMetaCache().invalidate(docId);
        backend.audit().record("[AUDIT] 文档已从回收站恢复 operator={} docId={} file={}",
                RequestUser.uid(), docId, doc.getFileName());
    }

    private static String effectiveKb(DocumentRecycleService backend, AiDocument doc) {
        return doc.getKbId() == null || doc.getKbId().isBlank()
                ? backend.kbResolver().defaultKbId() : doc.getKbId();
    }

    private static void validateKb(KnowledgeBase kb) {
        if (kb == null || (kb.getDeleted() != null && kb.getDeleted() == 1)) {
            throw new BizException("该文档所属知识库已删除，无法恢复；可先确认知识库，或直接彻底删除该文档");
        }
    }

    private static void reindexIfActive(DocumentRecycleService backend, AiDocument doc, String docId) {
        if (doc.getStatus() == null || doc.getStatus() != 0) { return; }
        try {
            List<Knowledge> blocks = backend.knowledgeMapper().selectList(
                    new LambdaQueryWrapper<Knowledge>().eq(Knowledge::getDocId, docId));
            if (!blocks.isEmpty()){ backend.keywordIndexService().indexChunks(blocks); }
        } catch (Exception e) {
            log.warn("[{}] 恢复后关键词索引灌回失败（可稍后 /reindex 修复）: {}", docId, e.getMessage());
        }
    }
}
