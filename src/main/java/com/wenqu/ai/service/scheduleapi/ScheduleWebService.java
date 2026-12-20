package com.wenqu.ai.service.scheduleapi;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.ScheduleTriggerRequest;
import com.wenqu.ai.schedule.ScheduleCenter;
import com.wenqu.ai.service.ScheduleAdminService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 定时任务管理中心接口编排（快照、手动触发、执行日志）。 */
@Service
@RequiredArgsConstructor
public class ScheduleWebService {

    private final ScheduleCenter scheduleCenter;
    private final ScheduleAdminService scheduleAdminService;

    public ResultJson tasks() {
        return ResultJson.ok(scheduleCenter.snapshot());
    }

    public ResultJson trigger(ScheduleTriggerRequest body) {
        String name = body == null ? null : body.getName();
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("缺少任务名 name");
        }
        return ResultJson.ok(scheduleCenter.triggerNow(name.trim()));
    }

    public ResultJson runs(String taskName, Integer success, int page, int size) {
        return ResultJson.ok(scheduleAdminService.listRuns(taskName, success, page, size));
    }

    public ResultJson clearRuns() {
        return ResultJson.ok(scheduleAdminService.clearRuns());
    }
}
