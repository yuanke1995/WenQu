package com.wenqu.ai.service.document;

import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.vo.document.ParseDeadTaskVo;
import com.wenqu.ai.vo.document.ParseQueueStatsVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 解析队列的读入口：单库统计、作废任务清单与按任务查文档。
 * <p>从 {@link DocumentService} 抽出，保持默认库口径（并上 kb_id 为空的历史任务/文档）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentQueueViewService {

    private final ParseQueueService parseQueue;
    private final KnowledgeBaseMapper kbMapper;
    private final AiDocumentMapper documentMapper;

    /**
     * 单库解析队列统计（文档管理页页头「排队 N / 执行 M」）：只看该库的任务。
     * 默认库口径与 {@link DocumentService#list(String)} 一致：并上 kb_id 为空的历史文档任务。
     */
    public ParseQueueStatsVo queueStats(String kbId) {
        if (kbId == null || kbId.isBlank()){ return parseQueue.queueStats(); }
        KnowledgeBase kb = kbMapper.selectById(kbId);
        boolean includeNullKb = kb != null && Integer.valueOf(1).equals(kb.getIsDefault());
        return parseQueue.queueStats(kbId, includeNullKb);
    }

    /**
     * 终态失败（作废）解析任务清单：文档管理页「作废」胶囊下钻用。
     * 默认库口径与 {@link DocumentService#list(String)} 一致：并上 kb_id 为空的历史任务。
     */
    public List<ParseDeadTaskVo> deadTasks(String kbId) {
        if (kbId == null || kbId.isBlank()){ return parseQueue.deadTasks(null, false); }
        KnowledgeBase kb = kbMapper.selectById(kbId);
        boolean includeNullKb = kb != null && Integer.valueOf(1).equals(kb.getIsDefault());
        return parseQueue.deadTasks(kbId, includeNullKb);
    }

    /**
     * 按解析任务 ID 取所属文档（删除任务前校验管理权用）：任务行可能对应已删文档，
     * 此时返回 null，调用方据此放行「孤儿任务清理」。
     */
    public AiDocument getDocByTask(String taskId) {
        try {
            String docId = parseQueue.getTaskDocId(taskId);
            if (docId == null){ return null; }
            return documentMapper.selectById(docId);
        } catch (Exception e) {
            log.warn("[DOC] 按任务查文档失败 task={}: {}", taskId, e.getMessage());
            return null;
        }
    }
}
