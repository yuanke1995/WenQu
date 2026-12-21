package com.wenqu.ai.schedule;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.ScheduleRunLogMapper;
import com.wenqu.ai.model.ScheduleRunLog;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;

/**
 * 定时任务执行日志落库与超期清理。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class ScheduleRunLogs {

    /** 执行日志 error_msg 截断长度（与 c_ai_schedule_run.error_msg 列宽一致） */
    private static final int ERROR_MAX_LEN = 1000;

    private final ScheduleRunLogMapper scheduleRunLogMapper;

    /** 一次任务执行的日志行内容。 */
    record RunLogEntry(String taskName, String trigger, boolean success, String error,
                       long durationMs, long startMs) {
    }

    void insertRunLog(RunLogEntry entry) {
        String error = entry.error();
        try {
            ScheduleRunLog row = new ScheduleRunLog();
            row.setId(UUID.randomUUID().toString());
            row.setTaskName(entry.taskName());
            row.setTriggerType(entry.trigger());
            row.setSuccess(entry.success() ? 1 : 0);
            row.setErrorMsg(error == null ? null
                    : (error.length() <= ERROR_MAX_LEN ? error : error.substring(0, ERROR_MAX_LEN)));
            row.setDurationMs(entry.durationMs());
            row.setStartedAt(LocalDateTime.ofInstant(Instant.ofEpochMilli(entry.startMs()),
                    ZoneId.systemDefault()));
            row.setFinishedAt(LocalDateTime.now());
            scheduleRunLogMapper.insert(row);
        } catch (Exception e) {
            log.warn("[Schedule] 执行日志落库失败（不影响任务）: task={} err={}",
                    entry.taskName(), e.getMessage());
        }
    }

    /** 执行日志超期物理清理（由「任务执行日志清理」任务周期调用；独立方法便于单测） */
    int purgeRunLogs(int retentionDays) {
        LocalDateTime before = LocalDateTime.now().minusDays(retentionDays);
        return scheduleRunLogMapper.delete(new LambdaQueryWrapper<ScheduleRunLog>()
                .lt(ScheduleRunLog::getStartedAt, before));
    }
}
