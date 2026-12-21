package com.wenqu.ai.service.document;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.ParseFatalException;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.AiDocument;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Component;

import java.util.List;
import com.wenqu.ai.service.knowledge.KeywordIndexService;

/**
 * 解析失败收口：删除感知短路、补偿清理、状态分流与异常上抛。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class DocumentParseFailureHandler {

    private final AiDocumentMapper documentMapper;
    private final KnowledgeMapper knowledgeMapper;
    private final DocumentParseState parseState;
    private final DocumentVectorOps vectorOps;
    private final KeywordIndexService keywordIndexService;
    private final DocumentFileStore fileStore;
    private final DocumentIngestService ingestService;

    void handleFailure(String docId, AiDocument doc, List<Document> aiDocs,
                       boolean hadExistingContent, Exception e) {
        // 删除场景：线程被 delete() 中断（interrupt）或检查点发现删除 → 只清理产物，不置失败状态
        if (parseState.isDeleted(docId)) {
            log.info("[{}] 解析已被删除中断: {}", docId, e.getMessage());
            ingestService.cleanupPartial(docId, aiDocs);
            return;
        }
        log.error("[{}] 解析失败: {}", docId, e.getMessage());
        cleanupPartialVectorsAndBlocks(docId, aiDocs);
        // 关键词索引同步：删除本次新增块（best-effort）
        keywordIndexService.deleteChunks(aiDocs.stream().map(Document::getId).toList());
        // 状态分流：**终态错误**（内容/格式类，重试也不会成功）→ 置失败；**偶发错误**（超时/IO/上游 5xx）
        // → 保持「解析中」，等队列退避重试。两者都必须把异常上抛给队列层——否则队列收不到失败信号，
        // 会把任务记成 succeeded 并发「解析完成」通知（文档却是失败态），且偶发错误永远得不到重试。
        FailureState state = failureState(docId, hadExistingContent, e);
        // 只写该写的列：全列 updateById(doc) 会把陈旧的 parse_progress/parse_desc 写回，
        // 且 failReason=null 被 NOT_NULL 策略跳过 → 上一次的失败原因残留。
        documentMapper.update(null, new LambdaUpdateWrapper<AiDocument>()
                .eq(AiDocument::getId, docId)
                .set(AiDocument::getStatus, state.status())
                .set(AiDocument::getFailReason, state.reason()));
        doc.setStatus(state.status());
        doc.setFailReason(state.reason());
        // 失败：进度保留最后值，desc 与状态口径一致（解析中就说重试，失败才说失败）
        parseState.update(docId, parseState.lastProgressOrZero(docId), state.desc(), true);
        // 上抛给队列层：任务状态（retryable/dead）与终态通知由它统一收口。
        // ParseFatalException 原样上抛（队列按它判终态不重试）；其余包成 RuntimeException 走退避重试。
        if (e instanceof ParseFatalException) {
            throw (ParseFatalException) e;
        }
        throw new RuntimeException(e.getMessage() == null ? e.toString() : e.getMessage(), e);
    }

    private void cleanupPartialVectorsAndBlocks(String docId, List<Document> aiDocs) {
        // 补偿清理：只清理本次新增的 aiDocs（删向量 + 物理删行），保留 diff 复用/已存在的旧块
        try {
            List<String> vectorIds = aiDocs.stream().map(Document::getId).toList();
            if (!vectorIds.isEmpty()) {
                vectorOps.storeOf(docId).delete(vectorIds);
            }
        } catch (Exception ex) {
            log.warn("[{}] 补偿删除向量失败: {}", docId, ex.getMessage());
        }
        for (Document d : aiDocs) {
            try {
                knowledgeMapper.physicalDeleteById(d.getId());
            } catch (Exception ex) {
                log.warn("[{}] 补偿删除知识块失败: {}", docId, ex.getMessage());
            }
        }
    }

    private FailureState failureState(String docId, boolean hadExistingContent, Exception e) {
        if (hadExistingContent) {
            // 重解析失败：未变旧块仍在（变更块已被 diff 清理），回退到生效状态继续可用
            return new FailureState(0,
                    "重解析失败，已保留上一版内容: " + DocumentTextUtils.truncate(e.getMessage()),
                    "解析失败(已回退旧内容)");
        }
        if (isFatalParseError(e)) {
            // 全新解析失败：无旧内容可回退，清理图片目录并置失败
            fileStore.cleanupImages(docId);
            return new FailureState(3, DocumentTextUtils.truncate(e.getMessage()), "解析失败");
        }
        // 偶发失败：文档保持「解析中」，由队列退避后重试；重试耗尽时队列会把它翻成 dead
        return new FailureState(2, null, "解析失败(将自动重试)");
    }

    /**
     * 是否终态错误（重试也不会成功）：与队列 {@code ParseQueueService.isFatal} 同一判据。
     * <p>
     * 判据口径必须与队列一致——两边都判终态才置文档失败态；只有一边判终态，
     * 就会出现「文档已置失败、任务却还在退避重试」的错位（重试成功后又得回写状态）。
     */
    private boolean isFatalParseError(Throwable e) {
        for (Throwable c = e; c != null; c = c.getCause()) {
            if (c instanceof ParseFatalException) {
                return true;
            }
        }
        return false;
    }

    private record FailureState(int status, String reason, String desc) {
    }
}
