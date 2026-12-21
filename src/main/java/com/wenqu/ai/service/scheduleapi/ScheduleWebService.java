package com.wenqu.ai.service.scheduleapi;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.ScheduleTriggerRequest;
import com.wenqu.ai.schedule.ScheduleCenter;
import com.wenqu.ai.service.ops.ScheduleAdminService;
import com.wenqu.ai.vo.schedule.ScheduleRunsClearedVo;
import com.wenqu.ai.vo.schedule.ScheduleRunsPageVo;
import com.wenqu.ai.vo.schedule.ScheduleTaskVo;
import com.wenqu.ai.vo.schedule.ScheduleTriggerVo;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 定时任务管理中心接口编排（快照、手动触发、执行日志）。 */
@Service
@RequiredArgsConstructor
public class ScheduleWebService {

    private final ScheduleCenter scheduleCenter;
    private final ScheduleAdminService scheduleAdminService;

    public ResultJson<List<ScheduleTaskVo>> tasks() {
        return ResultJson.ok(scheduleCenter.snapshot());
    }

    public ResultJson<ScheduleTriggerVo> trigger(ScheduleTriggerRequest body) {
        String name = body == null ? null : body.getName();
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("缺少任务名 name");
        }
        return ResultJson.ok(scheduleCenter.triggerNow(name.trim()));
    }

    public ResultJson<ScheduleRunsPageVo> runs(String taskName, Integer success, int page, int size) {
        return ResultJson.ok(scheduleAdminService.listRuns(taskName, success, page, size));
    }

    public ResultJson<ScheduleRunsClearedVo> clearRuns() {
        return ResultJson.ok(scheduleAdminService.clearRuns());
    }
}
