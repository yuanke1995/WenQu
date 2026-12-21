package com.wenqu.ai.service.document;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.AiDocumentVersion;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.util.RequestUser;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Objects;

/**
 * 文档彻底删除的物理清除路径（从 {@link DocumentRecycleService#purge(String)} 抽出）：
 * 向量 → 附加索引 → GraphRAG → 知识块 → 关键词索引 → 版本快照 → 文档行（物理）→ 图片/源文件。
 */
@Slf4j
final class DocumentPurgeOps {

    private DocumentPurgeOps() {
    }

    /**
     * 彻底删除（回收站「彻底删除」/ 清空回收站 / 解析中文档删除共用的物理清除路径）：
     * 向量 → 附加索引 → GraphRAG → 知识块 → 关键词索引 → 版本快照 → 文档行（物理）→ 图片/源文件。
     * 删除顺序保证失败可重试不产生不可追溯孤儿；解析中断逻辑保留（parsing 路入口）。
     */
    static void purge(DocumentRecycleService backend, String docId) {
        // 立即标记删除 + 中断解析线程（图片 join 等待立即响应，不再等阶段检查点）
        // 多实例语义：deletedFlags/parseThreads 为进程内存态——本实例解析的任务可立即中断；
        // 其他实例上运行的解析任务由 isDocAlive 的 DB 兜底感知（删除后 selectById 为 null），
        // 在阶段检查点（入库每 10 块/向量化每批）秒级停止并清理产物，保证跨实例不产生孤儿数据。
        backend.parseState().markDeleted(docId);
        interruptParseThread(backend, docId);
        List<Knowledge> chunks = backend.knowledgeMapper().selectList(
                new LambdaQueryWrapper<Knowledge>().eq(Knowledge::getDocId, docId));
        // 删除顺序：先删向量，成功后再删 MySQL 行。
        // 反序会产生"MySQL 已删、向量残留"的不可见孤儿（无 knowledgeId 可追溯，只能整库重建）；
        // 本序若向量删除失败则保留 MySQL 行并抛错，用户可重试删除，不产生不可追溯残留。
        deleteVectors(backend, docId, chunks);
        // QA/子块附加索引随文档删除（向量失败不中止删除，行删除兜底；向量残留可整库重建清理）
        backend.vectorOps().deleteExtrasByDoc(docId);
        // GraphRAG：该文档的三元组与抽取记录随删（实体保留——无三元组引用的实体不参与图扩展，无害）
        deleteGraph(backend, docId);
        // 核心 DB 删除收进一个事务：知识块 / 版本快照 / 文档行要么一起消失，要么一起保留等重试。
        // 向量与文件不可事务化，仍按「先向量后 DB」；失败可重试，不会留下不可追溯的孤儿。
        deleteRows(backend, docId);
        backend.keywordIndexService().deleteByDoc(docId); // 关键词索引同步（best-effort）
        backend.documentMetaCache().invalidate(docId);
        // 引用关系清理（纯派生数据，随文档删除）
        backend.fileStore().cleanupImages(docId);
        backend.fileStore().cleanupSourceFile(docId);
        backend.audit().record("[AUDIT] 文档已彻底删除 operator={} docId={}", RequestUser.uid(), docId);
    }

    private static void interruptParseThread(DocumentRecycleService backend, String docId) {
        Thread parseThread = backend.parseState().threadOf(docId);
        if (parseThread != null && parseThread.isAlive()) {
            parseThread.interrupt();
            log.info("[{}] 删除时中断解析线程", docId);
        }
    }

    private static void deleteVectors(DocumentRecycleService backend, String docId, List<Knowledge> chunks) {
        if (chunks.isEmpty()) { return; }
        List<String> vectorIds = chunks.stream().map(Knowledge::getVectorId)
                .filter(Objects::nonNull).filter(s -> !s.isBlank()).toList();
        if (vectorIds.isEmpty()) { return; }
        try {
            backend.vectorOps().storeOf(docId).delete(vectorIds);
        } catch (Exception e) {
            backend.parseState().clearDeleted(docId); // 删除未完成，撤销删除标志避免误停后续解析
            log.error("[{}] 删除向量失败，已中止删除（MySQL 记录保留，可重试）: {}", docId, e.getMessage());
            throw new BizException("删除向量失败，文档未删除，请稍后重试");
        }
    }

    private static void deleteGraph(DocumentRecycleService backend, String docId) {
        try {
            backend.graphRagService().onDocDeleted(docId);
        } catch (Exception e) {
            log.warn("[{}] GraphRAG 清理失败（不影响删除）: {}", docId, e.getMessage());
        }
    }

    private static void deleteRows(DocumentRecycleService backend, String docId) {
        new TransactionTemplate(backend.txManager()).executeWithoutResult(status -> {
            backend.knowledgeMapper().delete(new LambdaQueryWrapper<Knowledge>().eq(Knowledge::getDocId, docId));
            backend.versionMapper().delete(new LambdaQueryWrapper<AiDocumentVersion>()
                    .eq(AiDocumentVersion::getDocId, docId));
            backend.documentMapper().hardDelete(docId);
        });
    }
}
