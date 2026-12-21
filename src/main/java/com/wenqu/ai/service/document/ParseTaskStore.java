package com.wenqu.ai.service.document;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.ParseTaskMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.ParseTask;
import com.wenqu.ai.vo.document.ParseDeadTaskVo;
import com.wenqu.ai.vo.document.ParseQueueStatsVo;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 解析任务表与文档行的读写访问（入队、清理、作废清单、队列统计）。
 */
@Slf4j
final class ParseTaskStore {

    private final ParseTaskMapper parseTaskMapper;
    /** 文档行只读（入队租户跟文档走） */
    private final AiDocumentMapper aiDocumentMapper;

    ParseTaskStore(ParseTaskMapper parseTaskMapper, AiDocumentMapper aiDocumentMapper) {
        this.parseTaskMapper = parseTaskMapper;
        this.aiDocumentMapper = aiDocumentMapper;
    }

    /**
     * 登记一个解析任务（上传/重解析/网页导入统一入口）。
     * 只写库，不碰线程池、不解析，调用方在请求线程里调也毫无压力。
     */
    String enqueue(String docId, String kbId, int priority) {
        ParseTask task = new ParseTask();
        task.setDocId(docId);
        task.setKbId(kbId);
        task.setStatus(ParseTask.STATUS_QUEUED);
        task.setAttempt(0);
        task.setMaxAttempt(Math.max(1, ConfigDefaults.PARSE_RETRY_MAX_ATTEMPTS));
        task.setNextRunAt(LocalDateTime.now());
        task.setPriority(priority);
        task.setCreateTime(LocalDateTime.now());
        // 租户跟文档走：自动刷新这类由调度线程入队的任务没有请求身份，不显式带上就会落表默认租户，
        // 之后执行/退避/终态回收都会因租户不一致而匹配 0 行。
        AiDocument doc = aiDocumentMapper.selectById(docId);
        if (doc != null && doc.getTenantId() != null && !doc.getTenantId().isBlank()) {
            task.setTenantId(doc.getTenantId());
        }
        parseTaskMapper.insert(task);
        log.info("[PARSE-QUEUE] 入队 task={} doc={} 当前排队 {}", task.getId(), docId, queuedCount());
        return task.getId();
    }

    /** 重解析/重新上传前清掉该文档的全部既有任务行（含作废/孤儿行） */
    void purgeByDoc(String docId) {
        try {
            int n = parseTaskMapper.purgeByDoc(docId);
            if (n > 0){ log.info("[PARSE-QUEUE] 已清理 doc={} 的 {} 条既有任务", docId, n); }
        } catch (Exception e) {
            log.warn("[PARSE-QUEUE] 清理既有任务失败 doc={}: {}", docId, e.getMessage());
        }
    }

    /** 终态失败任务清单（文档管理页「作废」抽屉下钻用） */
    List<ParseDeadTaskVo> deadTasks(String kbId, boolean includeNullKb) {
        try {
            return ParseQueueViews.deadTasks(parseTaskMapper.listDead(kbId, includeNullKb));
        } catch (Exception e) {
            log.warn("[PARSE-QUEUE] 查作废任务失败: {}", e.getMessage());
            return List.of();
        }
    }

    /** 删除一条终态失败（status=4）的解析任务行 */
    int deleteTask(String taskId) {
        try {
            return parseTaskMapper.deleteDead(taskId);
        } catch (Exception e) {
            log.warn("[PARSE-QUEUE] 删除任务失败 task={}: {}", taskId, e.getMessage());
            return 0;
        }
    }

    /** 取任务所属文档 ID（任务/文档已删返回 null） */
    String getTaskDocId(String taskId) {
        try {
            ParseTask t = parseTaskMapper.selectById(taskId);
            return t == null ? null : t.getDocId();
        } catch (Exception e) {
            log.warn("[PARSE-QUEUE] 查任务失败 task={}: {}", taskId, e.getMessage());
            return null;
        }
    }

    /** 该文档是否还有未结束的解析任务 */
    boolean hasActiveTask(String docId) {
        try {
            return parseTaskMapper.selectCount(new LambdaQueryWrapper<ParseTask>()
                    .eq(ParseTask::getDocId, docId)
                    .in(ParseTask::getStatus, ParseTask.STATUS_QUEUED, ParseTask.STATUS_RUNNING,
                            ParseTask.STATUS_RETRYABLE)) > 0;
        } catch (Exception e) {
            log.warn("[PARSE-QUEUE] 查活跃任务失败 doc={}: {}", docId, e.getMessage());
            return false;
        }
    }

    /** 队列统计（全平台口径） */
    ParseQueueStatsVo queueStats(int capacity, Integer activeCount, Integer queueSize) {
        try {
            return ParseQueueViews.statsOf(parseTaskMapper.queueStats(), capacity, activeCount, queueSize);
        } catch (Exception e) {
            log.warn("[PARSE-QUEUE] 队列统计失败: {}", e.getMessage());
            return ParseQueueViews.statsOf(null, capacity, null, null);
        }
    }

    /** 单库队列统计（文档管理页页头展示用） */
    ParseQueueStatsVo queueStats(String kbId, boolean includeNullKb, int capacity,
                                 Integer activeCount, Integer queueSize) {
        try {
            return ParseQueueViews.statsOf(parseTaskMapper.queueStatsByKb(kbId, includeNullKb),
                    capacity, activeCount, queueSize);
        } catch (Exception e) {
            log.warn("[PARSE-QUEUE] 单库队列统计失败（kbId={}）: {}", kbId, e.getMessage());
            return ParseQueueViews.statsOf(null, capacity, null, null);
        }
    }

    /** 当前排队数（入队日志与背压判断用） */
    long queuedCount() {
        try {
            return ParseQueueViews.num(parseTaskMapper.queueStats().get("queued"));
        } catch (Exception e) {
            return -1;
        }
    }
}
