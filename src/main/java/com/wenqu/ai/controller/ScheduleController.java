package com.wenqu.ai.controller;

import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.vo.schedule.ScheduleRunsClearedVo;
import com.wenqu.ai.vo.schedule.ScheduleRunsPageVo;
import com.wenqu.ai.vo.schedule.ScheduleTaskVo;
import com.wenqu.ai.vo.schedule.ScheduleTriggerVo;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.ScheduleTriggerRequest;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.scheduleapi.ScheduleWebService;
import com.wenqu.ai.service.task.TaskChannels;
import com.wenqu.ai.service.task.TaskEventHub;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/** 定时任务管理（ScheduleCenter 运行快照 / 执行日志 / 手动触发）：本类只做 HTTP 路由，逻辑在 service.scheduleapi。 */
@RestController
@RequestMapping("/api/ai/schedule")
@RequiredArgsConstructor
@Tag(name = "定时任务管理", description = "任务运行快照、执行日志查询与手动触发（ScheduleCenter）")
public class ScheduleController {

    private final ScheduleWebService webService;
    private final TaskEventHub taskEventHub;

    @Operation(summary = "任务快照", description = "全部注册任务的元数据与运行统计：实时间隔/暂停态、上次结果与耗时、"
            + "下次预期触发时间（now 为服务端当前时间，前端算倒计时用）")
    @Permission("schedule:admin")
    @GetMapping("/tasks")
    public ResultJson<List<ScheduleTaskVo>> tasks() {
        return webService.tasks();
    }

    @Operation(summary = "定时任务执行状态流", description = "任务执行完成推送；手动触发后据此刷新快照与日志")
    @Permission("schedule:admin")
    @GetMapping(value = "/stream", produces = "text/event-stream;charset=UTF-8")
    public SseEmitter stream() {
        return taskEventHub.subscribe(TaskChannels.SCHEDULE);
    }

    @Operation(summary = "手动触发一次", description = "body: {name:任务名}——复用同一防重叠与执行管线（trigger=manual 落日志）；"
            + "暂停中的任务也允许手动触发；上一轮还在跑时返回 accepted=false")
    @Permission("schedule:admin")
    @PostMapping("/tasks/trigger")
    public ResultJson<ScheduleTriggerVo> trigger(@RequestBody ScheduleTriggerRequest body) {
        return webService.trigger(body);
    }

    @Operation(summary = "执行日志", description = "c_ai_schedule_run 分页（只记有信息量的执行：失败/手动触发/有产出；"
            + "解析队列扫描等高频任务空跑不落行）。筛选：taskName 任务名、success 1/0")
    @Permission("schedule:admin")
    @GetMapping("/runs")
    public ResultJson<ScheduleRunsPageVo> runs(@RequestParam(value = "taskName", required = false) String taskName,
                           @RequestParam(value = "success", required = false) Integer success,
                           @RequestParam(value = "page", defaultValue = "1") int page,
                           @RequestParam(value = "size", defaultValue = "20") int size) {
        return webService.runs(taskName, success, page, size);
    }

    @Operation(summary = "清空执行日志", description = "物理删除全部执行日志（不等保留期清理任务），返回删除行数")
    @Permission("schedule:admin")
    @DeleteMapping("/runs")
    public ResultJson<ScheduleRunsClearedVo> clearRuns() {
        return webService.clearRuns();
    }
}
