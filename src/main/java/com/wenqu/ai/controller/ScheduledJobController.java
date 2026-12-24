package com.wenqu.ai.controller;

import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.wenqu.ai.vo.common.BatchResultVo;
import com.wenqu.ai.vo.schedule.ScheduledJobBriefVo;
import com.wenqu.ai.vo.schedule.ScheduledJobOverviewVo;
import com.wenqu.ai.vo.schedule.ScheduledJobVo;
import com.wenqu.ai.vo.schedule.ScheduledRunVo;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.ScheduledJobRequest;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.scheduleapi.ScheduledJobWebService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * 定时执行智能体接口（个人资产）：每人管自己的任务，归属校验在 Service（{@code mustOwn}）里做。
 * <p>
 * 本类只做 HTTP 路由与请求 DTO 绑定；业务异常转统一错误响应的编排在 service.scheduleapi。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/scheduled")
@RequiredArgsConstructor
@Tag(name = "定时任务", description = "定时执行智能体（个人资产）")
public class ScheduledJobController {

    private final ScheduledJobWebService webService;

    @Operation(summary = "我的定时任务", description = "按创建时间倒序，附最近一次执行状态、运行中标记与近 7 天健康度")
    @Permission("scheduled:read")
    @GetMapping("/list")
    public ResultJson<List<ScheduledJobVo>> list(@RequestParam(value = "workspaceId",

            required = false) String workspaceId) {
        return webService.list(workspaceId);
    }

    @Operation(summary = "页头总览", description = "任务数/启用数/运行中/今日已跑与待跑/近 7 天成功率/需关注数")
    @Permission("scheduled:read")
    @GetMapping("/overview")
    public ResultJson<ScheduledJobOverviewVo> overview() {
        return webService.overview();
    }

    @Operation(summary = "周期预览", description = "按 cron + timezone 计算接下来 N 次执行时刻；与调度器共用同一套解析")
    @Permission("scheduled:read")
    @GetMapping("/preview")
    public ResultJson<List<String>> preview(@RequestParam("cron") String cron,
                              @RequestParam(value = "timezone", required = false) String timezone,
                              @RequestParam(value = "count", required = false, defaultValue = "3") int count) {
        return webService.preview(cron, timezone, count);
    }

    @Operation(summary = "任务详情")
    @Permission("scheduled:read")
    @GetMapping("/{id}")
    public ResultJson<ScheduledJobVo> detail(@PathVariable("id") String id) {
        return webService.detail(id);
    }

    @Operation(summary = "新建定时任务", description = "cron 为 5 段（分 时 日 月 周），按 timezone 解释")
    @Permission("scheduled:write")
    @PostMapping
    public ResultJson<ScheduledJobBriefVo> create(@RequestBody ScheduledJobRequest body) {
        return webService.create(body);
    }

    @Operation(summary = "修改定时任务", description = "改 cron / 时区 / 启停后会自动重算下次执行时刻")
    @Permission("scheduled:write")
    @PutMapping("/{id}")
    public ResultJson<ScheduledJobBriefVo> update(@PathVariable("id") String id,
        @RequestBody ScheduledJobRequest body) {
        return webService.update(id, body);
    }

    @Operation(summary = "删除定时任务", description = "软删；已产生的执行记录与结果会话保留")
    @Permission("scheduled:delete")
    @DeleteMapping("/{id}")
    public ResultJson<Void> delete(@PathVariable("id") String id) {
        return webService.delete(id);
    }

    @Operation(summary = "批量删除定时任务", description = "body: {ids:[...]}；只删本人的（逐条按单条口径）；"
            + "返回 {succeeded:[id], failed:[{id,name,error}]}；已产生的执行记录与结果会话保留")
    @Permission("scheduled:delete")
    @PostMapping("/batch-delete")
    public ResultJson<BatchResultVo> batchDelete(@RequestBody ScheduledJobRequest body) {
        return webService.batchDelete(body);
    }

    @Operation(summary = "批量启用/停用定时任务", description = "body: {ids:[...], enabled:true|false}；只操作本人的；"
            + "启用时从当前时刻往后重算下次执行；返回 {succeeded:[id], failed:[{id,name,error}]}")
    @Permission("scheduled:write")
    @PostMapping("/batch-enabled")
    public ResultJson<BatchResultVo> batchEnabled(@RequestBody ScheduledJobRequest body) {
        return webService.batchEnabled(body);
    }

    @Operation(summary = "撤销删除", description = "软删恢复为停用态（不自动重新启用，避免误删后自动开跑）")
    @Permission("scheduled:delete")
    @PostMapping("/{id}/restore")
    public ResultJson<Void> restore(@PathVariable("id") String id) {
        return webService.restore(id);
    }

    @Operation(summary = "跳过下一次", description = "把 next_run_at 推进到再下一次；已到期时不先补跑")
    @Permission("scheduled:write")
    @PostMapping("/{id}/skip-next")
    public ResultJson<ScheduledJobVo> skipNext(@PathVariable("id") String id) {
        return webService.skipNext(id);
    }

    @Operation(summary = "启用/停用", description = "body: {enabled: true|false}；启用时从当前时刻往后重算下次执行")
    @Permission("scheduled:write")
    @PutMapping("/{id}/enabled")
    public ResultJson<ScheduledJobBriefVo> toggle(@PathVariable("id") String id,
        @RequestBody ScheduledJobRequest body) {
        return webService.toggle(id, body);
    }

    @Operation(summary = "立即执行一次", description = "异步执行（不等结果）；状态与回答看执行历史与该任务的结果会话")
    @Permission("scheduled:run")
    @PostMapping("/{id}/run")
    public ResultJson<ScheduledJobVo> runNow(@PathVariable("id") String id) {
        return webService.runNow(id);
    }

    @Operation(summary = "执行历史", description = "最近 N 次执行的触发方式/状态/回答摘录（正文在结果会话里）")
    @Permission("scheduled:read")
    @GetMapping("/{id}/runs")
    public ResultJson<List<ScheduledRunVo>> runs(@PathVariable("id") String id,
                           @RequestParam(value = "limit", required = false, defaultValue = "20") int limit) {
        return webService.runs(id, limit);
    }
}
