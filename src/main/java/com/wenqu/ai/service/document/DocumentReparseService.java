package com.wenqu.ai.service.document;

import org.springframework.stereotype.Service;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.model.AiDocument;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 文档重解析入口：背压检查、CAS 抢占、版本快照与任务入队。
 * <p>从 {@link DocumentService} 抽出，保持原有异常文案、写入列与副作用顺序。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentReparseService {

    private final AiDocumentMapper documentMapper;
    private final ParseQueueService parseQueue;
    private final DocumentIngestService ingestService;
    private final DocumentVersionService versionService;
    private final DocumentMetaCache documentMetaCache;
    private final DocumentParseState parseState;

    /**
     * 重解析（复用源文件重新走解析流程）
     */
    public void reparse(String docId) {
        AiDocument doc = documentMapper.selectById(docId);
        if (doc == null){ throw new BizException("文档不存在"); }
        // 背压先判：CAS 会先把文档置"解析中"，判晚了回滚也会留下脏状态
        if (parseQueue.isBackpressured()) {
            throw new BizException("解析队列已满（" + parseQueue.queuedCount() + "/" + parseQueue.capacity()
                    + "），请稍后再试");
        }
        // 并发防护（多实例也原子）：CAS 抢占"解析中"状态，失败说明已有解析在进行
        ingestService.tryLockParsing(docId);

        // 重解析前先保存当前状态快照（作为版本历史）；旧知识块保留给增量对比（diff），由 processUpload 匹配复用/清理变更块
        try {
            versionService.saveSnapshot(docId, doc.getVersion() == null ? 0 : doc.getVersion());
        } catch (Exception e) {
            log.warn("重解析前保存快照失败: {}", e.getMessage());
        }
        // 不整体删除旧向量与知识块：processUpload 的 diff 式重建依赖它们做 content_hash 匹配
        // （未变块保留 id+向量，变更/删除块由 processUpload 清理；失败时旧内容可回退保留）
        // 也不清空图片目录：内容寻址文件名下，未变图片文件保留供复用块引用，变更/删除图的旧文件由 processUpload 成功后孤儿清扫
        doc.setStatus(2);
        doc.setFailReason(null);
        // 只写该写的列：updateById 全列回写 + NOT_NULL 策略会让 failReason=null 被跳过，
        // 上一次的失败原因残留在文档上（重解析成功后仍挂着旧错误）
        documentMapper.update(null, new LambdaUpdateWrapper<AiDocument>()
                .eq(AiDocument::getId, docId)
                .set(AiDocument::getStatus, 2)
                .set(AiDocument::getFailReason, null));
        documentMetaCache.invalidate(docId);
        updateProgress(docId, 0, "重新解析中（已入队）");

        // 清掉该文档全部既有任务（含作废/孤儿行），随后 enqueue 一条新任务——保证同一文档只有一条有效任务
        parseQueue.purgeByDoc(docId);
        // 登记驱动：手动重解析优先级高于自动排队（priority=1）
        parseQueue.enqueue(docId, doc.getKbId(), 1);
    }

    private void updateProgress(String docId, int progress, String desc) {
        parseState.update(docId, progress, desc, false);
    }
}
