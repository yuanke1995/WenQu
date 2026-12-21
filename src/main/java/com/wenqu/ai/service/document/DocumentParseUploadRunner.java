package com.wenqu.ai.service.document;

import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.parser.DocumentParser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import com.wenqu.ai.service.agents.VisionService;
import com.wenqu.ai.service.config.ConfigService;

/**
 * 解析执行编排：解析 → 差异重建 → 向量化 → 附加索引 → 成功收口 / 失败补偿。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class DocumentParseUploadRunner {

    private final DocumentParseState parseState;
    private final ConfigService configService;
    private final VisionService visionService;
    private final DocumentParseChunkLoader chunkLoader;
    private final DocumentParseBlockDiffer blockDiffer;
    private final DocumentParseEmbedder embedder;
    private final DocumentParseEnricher enricher;
    private final DocumentParseCompleter completer;
    private final DocumentParseFailureHandler failureHandler;
    private final DocumentParseGuard guard;

    /**
     * 异步解析核心：解析 → MySQL 元数据 + 向量 → 状态置 0；失败按错误类型分流 + 补偿清理 + 异常上抛
     * <p>
     * 失败必须上抛给 {@link ParseQueueService}：队列据此判定 retryable/dead 并发终态通知。
     * 在此吞掉异常会让队列把任务记成 succeeded 并发「解析完成」通知，而文档实际是失败态。
     */
    void processUpload(String docId, String fileName, Path source, DocumentParser parser) {
        AiDocument doc = chunkLoader.loadDoc(docId);
        if (doc == null) {
            return;
        }
        List<Document> aiDocs = new ArrayList<>();
        // 重解析场景（diff 前已有旧知识块）：解析失败时保留旧块回退生效，不整表清空（先建后删容错）
        boolean[] hadExistingContent = {false};
        try {
            // 新解析任务：清残留删除标志 + 记录线程（供 delete() 中断）
            parseState.clearDeleted(docId);
            parseState.bindThread(docId, Thread.currentThread());
            var parsed = chunkLoader.parseChunks(docId, doc, fileName, source, parser);
            var chunks = parsed.chunks();
            // 删除感知：解析过程中文档被删除则立即停止并清理本次产物（避免孤儿数据/白耗资源）
            if (!guard.ensureAlive(docId, aiDocs)) {
                return;
            }
            parseState.update(docId, 30, "分块完成,准备入库");
            var diff = blockDiffer.diffAndInsert(docId, chunks, aiDocs, parsed.overlap(), hadExistingContent);
            if (diff.aborted()) {
                return;
            }
            if (!embedder.vectorize(docId, aiDocs)) {
                return;
            }
            var enrich = enricher.enrich(docId, diff.newBlocks());
            completer.complete(new DocumentParseCompleter.CompleteSpec(docId, doc, chunks.size(),
                    parser, parsed.truncatedChunks(), diff.reused(), diff.added(),
                    diff.staleOld(), enrich));
        } catch (Exception e) {
            failureHandler.handleFailure(docId, doc, aiDocs, hadExistingContent[0], e);
        } finally {
            // 清理解析线程引用与删除标志（delete() 的 DB 物理删除仍可兜底 isDocAlive）
            parseState.unbindThread(docId);
            parseState.clearDeleted(docId);
            configService.clearOverride();
            visionService.clearParseScope();
        }
    }
}
