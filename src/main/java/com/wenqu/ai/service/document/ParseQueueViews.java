package com.wenqu.ai.service.document;

import com.wenqu.ai.vo.document.ParseDeadTaskVo;
import com.wenqu.ai.vo.document.ParseQueueStatsVo;

import java.time.LocalDateTime;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;

/**
 * 解析队列查询结果到响应体的映射（作废任务清单 / 队列统计）。
 */
final class ParseQueueViews {

    private ParseQueueViews() {
    }

    /** 终态失败任务行 → 作废任务 VO 列表 */
    static List<ParseDeadTaskVo> deadTasks(List<Map<String, Object>> rows) {
        return rows.stream()
                .map(r -> new ParseDeadTaskVo(
                        str(r.get("task_id")),
                        str(r.get("doc_id")),
                        str(r.get("kb_id")),
                        intOf(r.get("attempt")),
                        intOf(r.get("max_attempt")),
                        str(r.get("error")),
                        timeOf(r.get("finish_time")),
                        r.get("file_name") == null ? null : String.valueOf(r.get("file_name"))))
                .toList();
    }

    /** 统计行 → 响应体；row 为 null 按全零降级（统计失败不阻断页面） */
    static ParseQueueStatsVo statsOf(Map<String, Object> row, int capacity,
                                     Integer activeCount, Integer queueSize) {
        return new ParseQueueStatsVo(
                row == null ? 0L : num(row.get("queued")),
                row == null ? 0L : num(row.get("running")),
                row == null ? 0L : num(row.get("dead")),
                capacity,
                row == null ? null : activeCount,
                row == null ? null : queueSize);
    }

    static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    static Integer intOf(Object v) {
        return v instanceof Number n ? n.intValue() : null;
    }

    static LocalDateTime timeOf(Object v) {
        if (v instanceof LocalDateTime t){ return t; }
        if (v instanceof Timestamp ts){ return ts.toLocalDateTime(); }
        return null;
    }

    static long num(Object o) {
        if (o == null){ return 0L; }
        if (o instanceof Number n){ return n.longValue(); }
        try {
            return Long.parseLong(String.valueOf(o).trim());
        } catch (Exception e) {
            return 0L;
        }
    }
}
