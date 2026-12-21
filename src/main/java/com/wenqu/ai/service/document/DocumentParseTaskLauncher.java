package com.wenqu.ai.service.document;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.ParseFatalException;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.parser.DocumentParser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 解析任务入口与终态失败收口。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class DocumentParseTaskLauncher {

    private final AiDocumentMapper documentMapper;
    private final KnowledgeMapper knowledgeMapper;
    private final DocumentFileStore fileStore;
    private final List<DocumentParser> parsers;
    private final DocumentParseState parseState;
    private final DocumentMetaCache documentMetaCache;
    private final DocumentParseUploadRunner uploadRunner;

    /**
     * 重解析/上传登记后的任务入口：由 {@link ParseQueueService} 在 worker 线程里调用。
     * 源文件缺失、格式不支持这类问题在这里一次性校验清楚（校验点在解析执行侧，登记侧无权拦）。
     */
    public void runParseTask(String taskId, String docId) throws Exception {
        AiDocument doc = documentMapper.selectById(docId);
        if (doc == null) {
            throw new ParseFatalException("文档不存在，无法解析");
        }
        Path source = fileStore.sourceFile(docId, doc.getFileName());
        if (!Files.exists(source)) {
            throw preflightFailure(doc, "源文件缺失，无法解析（请重新上传：" + doc.getFileName() + "）");
        }
        DocumentParser parser = parsers.stream().filter(p -> p.supports(doc.getFileType()))
                .findFirst().orElse(null);
        if (parser == null) {
            throw preflightFailure(doc, "不支持的文件格式: ." + doc.getFileType());
        }
        uploadRunner.processUpload(docId, doc.getFileName(), source, parser);
    }

    /**
     * 预检失败的收口：这类问题重跑不会自愈，判终态（不占退避重试）并把文档从「解析中」落回可读状态。
     * <p>
     * 回写必须在这里做而不是等 {@code processUpload} 的 catch：预检在那个 try 之前，失败时够不着它的
     * 回退逻辑，文档行会一直停在 status=2 —— 前端读成「永远已入队」，且重解析被 {@code tryLockParsing}
     * 的 CAS 永久拒绝（只剩删除能点）。状态口径与 processUpload 的失败分支一致：有旧块回退生效、无旧块置失败。
     */
    private ParseFatalException preflightFailure(AiDocument doc, String msg) {
        boolean hasOldChunks = knowledgeMapper.selectCount(
                new LambdaQueryWrapper<Knowledge>().eq(Knowledge::getDocId, doc.getId())) > 0;
        documentMapper.update(null, new LambdaUpdateWrapper<AiDocument>()
                .eq(AiDocument::getId, doc.getId())
                .eq(AiDocument::getStatus, 2)   // 只收自己刚置的「解析中」，不覆盖用户在这期间的停用/弃用
                .set(AiDocument::getStatus, hasOldChunks ? 0 : 3)
                .set(AiDocument::getFailReason,
                        DocumentTextUtils.truncate(hasOldChunks ? "重解析失败，已保留上一版内容: " + msg : msg))
                .set(AiDocument::getParseProgress, 0)
                .set(AiDocument::getParseDesc, hasOldChunks ? "解析失败(已回退旧内容)" : "解析失败"));
        parseState.clearProgress(doc.getId());
        return new ParseFatalException(msg);
    }

    /**
     * 解析终态失败的文档收口：由解析队列在任务判 dead 时调用（致命错误，或可重试错误退避耗尽）。
     * <p>
     * 为什么需要它：偶发失败时 {@code processUpload} 会把文档留在「解析中」等队列重试——
     * 若任务最终被判死（不再重试），文档必须同步落到终态，否则用户永远看到「解析中」，
     * 且 {@code tryLockParsing} 的 CAS 会永久拒绝再次重解析（只剩删除能点）。
     * 状态口径与 {@link #preflightFailure} 一致：有旧块回退生效、无旧块置失败。
     */
    public void markParseFailed(String docId, String msg) {
        try {
            AiDocument doc = documentMapper.selectById(docId);
            if (doc == null) {
                return;
            }
            boolean hasOldChunks = knowledgeMapper.selectCount(
                    new LambdaQueryWrapper<Knowledge>().eq(Knowledge::getDocId, docId)) > 0;
            documentMapper.update(null, new LambdaUpdateWrapper<AiDocument>()
                    .eq(AiDocument::getId, docId)
                    .eq(AiDocument::getStatus, 2)   // 只收自己置的「解析中」，不覆盖用户在这期间的停用/弃用
                    .set(AiDocument::getStatus, hasOldChunks ? 0 : 3)
                    .set(AiDocument::getFailReason,
                            DocumentTextUtils.truncate(hasOldChunks ? "重解析失败，已保留上一版内容: " + msg : msg))
                    .set(AiDocument::getParseProgress, 0)
                    .set(AiDocument::getParseDesc, hasOldChunks ? "解析失败(已回退旧内容)" : "解析失败"));
            documentMetaCache.invalidate(docId);
            parseState.clearProgress(docId);
        } catch (Exception e) {
            log.warn("[{}] 解析终态失败收口失败: {}", docId, e.getMessage());
        }
    }
}
