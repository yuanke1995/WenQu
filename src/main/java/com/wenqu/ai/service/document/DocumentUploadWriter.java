package com.wenqu.ai.service.document;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.service.knowledge.GraphDocMigration;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 文档入库落地：同名复用/替换（upsert）、源文件落盘、建记录并入解析队列、并发抢占锁。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentUploadWriter {

    private final AiDocumentMapper documentMapper;
    private final DocumentRecycleService recycleService;
    private final DocumentVersionService versionService;
    private final DocumentFileStore fileStore;
    private final ParseQueueService parseQueue;
    private final DocumentMetaCache documentMetaCache;
    private final GraphDocMigration graphDocMigration;
    private final DocumentVectorOps vectorOps;
    private final DocumentParseState parseState;
    private final DocumentUploadValidator validator;

    /** 同名上传串行锁：避免并发上传同一文件名时双方都判定"无可复用"而产生重复文档（单实例内有效） */
    private final Map<String, Object> uploadLocks = new ConcurrentHashMap<>();

    Object lockFor(String key) {
        return uploadLocks.computeIfAbsent(key, k -> new Object());
    }

    void unlock(String key, Object lock) {
        uploadLocks.remove(key, lock);
    }

    /** 解析进度上报（委托解析状态，节流语义见 DocumentParseState） */
    private void updateProgress(String docId, int progress, String desc) {
        parseState.update(docId, progress, desc);
    }

    /** 上传主体（已按文件名串行）：优先复用同名文档走 diff，否则新建 */
    AiDocument doUpload(DocumentUploadReq req) throws Exception {
        String fileName = req.fileName();
        String ext = req.ext();
        String description = req.description();
        String targetKbId = req.targetKbId();
        String visionRef = req.visionRef();
        String contentSha = req.contentSha() == null ? DocumentUploadValidator.sha256(req.file()) : req.contentSha();
        // 背压：队列排满时**在落盘建记录之前**就拒绝，而不是先收下、再在线程池里丢掉解析任务。
        if (parseQueue.isBackpressured()) {
            throw new BizException("解析队列已满（" + parseQueue.queuedCount() + "/" + parseQueue.capacity()
                    + "），请稍后再上传");
        }
        // 同名文档优先复用其 docId 走 diff 重解析（upsert 语义：文档身份/knowledgeId 稳定，未变块增量复用、只重嵌变更处）；
        // 无可复用（无同名，或同名均解析中已清理）时走全新上传
        AiDocument reusable = reusableTarget(fileName, targetKbId);
        if (reusable != null) {
            AiDocument doc = replaceExisting(reusable, new DocumentUploadReq(req.file(), fileName, ext, description,
                    req.parser(), targetKbId, visionRef, contentSha));
            // 同名复用是 upsert 语义：文档身份不变；目标库与现归属不同时移动归属（向量模型不同会异步迁移向量）
            if (targetKbId != null && !targetKbId.equals(doc.getKbId())) {
                moveDocToKb(doc, targetKbId);
            }
            return doc;
        }

        // 全新上传：源文件落盘（异步解析需要；重解析复用）
        AiDocument doc = new AiDocument();
        doc.setFileName(fileName);
        doc.setFileType(ext);
        doc.setContentSha256(contentSha);
        doc.setFileSize(req.file().getSize());
        doc.setStatus(2); // 解析中
        doc.setDescription(description);
        doc.setKbId(targetKbId);
        doc.setVisionRef(visionRef);
        doc.setCreatedBy(RequestUser.uid());
        documentMapper.insert(doc);
        documentMetaCache.invalidate(doc.getId());
        // 源文件落盘（解析期读取；重解析复用同一份）
        try {
            fileStore.saveSourceFile(req.file(), doc.getId(), fileName);
        } catch (Exception e) {
            // 补偿：源文件落盘失败时清理刚插入的记录，避免残留"解析中"脏数据
            log.warn("源文件落盘失败，清理记录: {} error={}", doc.getId(), e.getMessage());
            documentMapper.deleteById(doc.getId());
            throw e;
        }
        // 登记驱动：只往持久化队列塞一行任务就返回，解析由扫描器抢占执行。
        parseQueue.enqueue(doc.getId(), doc.getKbId(), 0);
        return doc;
    }

    /** 同名复用换库：更新归属并按同一口径迁移图谱与向量。 */
    private void moveDocToKb(AiDocument doc, String targetKbId) {
        String fromKbId = doc.getKbId();
        documentMapper.update(null, new LambdaUpdateWrapper<AiDocument>()
                .eq(AiDocument::getId, doc.getId())
                .set(AiDocument::getKbId, targetKbId)
                .set(AiDocument::getUpdateTime, java.time.LocalDateTime.now()));
        doc.setKbId(targetKbId);
        // 图谱随迁：同名复用换库与 moveDoc 同一口径，三元组/实体归属跟着文档走（旧库连带清理）
        graphDocMigration.migrateDocGraph(doc.getId(), fromKbId);
        vectorOps.migrateDocAsync(doc.getId(), fromKbId, targetKbId);
    }

    /**
     * 同名复用目标：查同名文档（status 0/2/3，弃用记录保留），优先复用最近一条 status 0（生效）、其次 status 3（失败）的，
     * 其余同名文档（含正在解析 status=2 的旧任务）删除，保持"替换"语义。无可复用返回 null。
     */
    private AiDocument reusableTarget(String fileName, String kbId) {
        List<AiDocument> existing = documentMapper.selectList(
                new LambdaQueryWrapper<AiDocument>()
                        .eq(AiDocument::getFileName, fileName)
                        .eq(AiDocument::getKbId, kbId)
                        .in(AiDocument::getStatus, 0, 2, 3)
                        .orderByDesc(AiDocument::getCreateTime)
                        .last("limit 10"));
        if (existing.isEmpty()){ return null; }
        // 优先最近一条生效(status=0)，其次最近一条失败(status=3)：复用后走 diff 增量，避免误删仍有内容的生效文档
        AiDocument target = existing.stream()
                .filter(d -> d.getStatus() != null && d.getStatus() == 0)
                .findFirst()
                .orElseGet(() -> existing.stream()
                        .filter(d -> d.getStatus() != null && d.getStatus() == 3)
                        .findFirst().orElse(null));
        String targetId = target == null ? "" : target.getId();
        for (AiDocument d : existing) {
            if (d.getId().equals(targetId)){ continue; }
            log.info("Replacing existing document: {} ({})", fileName, d.getId());
            recycleService.delete(d.getId());
        }
        return target;
    }

    /**
     * 同名替换：复用原 docId（覆盖源文件 + 走 diff 重解析）
     * 文档身份与 knowledgeId 保持稳定（历史引用/评估集不失效），未变块增量复用、只重嵌变更处。
     */
    AiDocument replaceExisting(AiDocument existing, DocumentUploadReq req) throws Exception {
        String description = req.description();
        String visionRef = req.visionRef();
        String contentSha = req.contentSha() == null ? DocumentUploadValidator.sha256(req.file()) : req.contentSha();
        String docId = existing.getId();
        int origStatus = existing.getStatus() == null ? 0 : existing.getStatus();
        // 未成功提交时一并回滚解析态字段：fail_reason 下方会置 null、parse_desc 会被改写为
        // "已提交,等待解析"，只回滚 status 会留下终态与描述不一致的脏数据
        Integer origProgress = existing.getParseProgress();
        String origParseDesc = existing.getParseDesc();
        String origFailReason = existing.getFailReason();
        // 并发防护（多实例也原子）：CAS 抢占"解析中"状态，失败说明已有解析在进行
        tryLockParsing(docId);
        boolean submitted = false;
        try {
            // 保留旧内容快照（可回滚）；旧块保留给 processUpload 的 diff 匹配
            try {
                versionService.saveSnapshot(docId, existing.getVersion() == null ? 0 : existing.getVersion());
            } catch (Exception e) {
                log.warn("[{}] 替换前保存快照失败: {}", docId, e.getMessage());
            }
            // 覆盖源文件（同 docId 同路径）；解析期由 runParseTask 按 docId 重新取路径读取
            fileStore.saveSourceFile(req.file(), docId, existing.getFileName());
            // 更新元数据并置解析中（visionRef 同步为本次上传的选择：null=清覆盖回跟随知识库）
            existing.setFileSize(req.file().getSize());
            existing.setContentSha256(contentSha);
            existing.setDescription(description);
            existing.setVisionRef(visionRef);
            existing.setStatus(2);
            existing.setFailReason(null);
            // 只写该写的列：全列 updateById + NOT_NULL 策略会让 failReason=null 被跳过，旧失败原因残留
            documentMapper.update(null, new LambdaUpdateWrapper<AiDocument>()
                    .eq(AiDocument::getId, docId)
                    .set(AiDocument::getFileSize, existing.getFileSize())
                    .set(AiDocument::getContentSha256, contentSha)
                    .set(AiDocument::getDescription, existing.getDescription())
                    .set(AiDocument::getVisionRef, existing.getVisionRef())
                    .set(AiDocument::getStatus, 2)
                    .set(AiDocument::getFailReason, null));
            documentMetaCache.invalidate(docId);
            updateProgress(docId, 0, "已提交,等待解析");

            // 登记驱动：入队一行任务即返回（解析由扫描器抢占执行，不再受线程池容量影响）
            parseQueue.purgeByDoc(docId);
            parseQueue.enqueue(docId, existing.getKbId(), 0);
            submitted = true;
            return existing;
        } finally {
            // 未成功提交解析任务时恢复原状态与解析态字段（避免卡在"解析中"或残留错误描述）
            if (!submitted) {
                try {
                    documentMapper.update(null, new LambdaUpdateWrapper<AiDocument>()
                            .eq(AiDocument::getId, docId)
                            .set(AiDocument::getStatus, origStatus)
                            .set(AiDocument::getParseProgress, origProgress)
                            .set(AiDocument::getParseDesc, origParseDesc)
                            .set(AiDocument::getFailReason, origFailReason));
                } catch (Exception ex) {
                    log.warn("[{}] 恢复文档状态失败: {}", docId, ex.getMessage());
                }
            }
        }
    }

    /** 并发防护（多实例也原子）：CAS 抢占"解析中"状态，失败说明已有解析在进行 */
    void tryLockParsing(String docId) {
        int locked = documentMapper.update(null, new LambdaUpdateWrapper<AiDocument>()
                .eq(AiDocument::getId, docId)
                .and(w -> w.ne(AiDocument::getStatus, 2).or().isNull(AiDocument::getStatus))
                .set(AiDocument::getStatus, 2));
        if (locked == 0) {
            throw new BizException("该文档正在解析中，请等待完成后再操作");
        }
    }
}
