package com.wenqu.ai.controller;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.TraceLabelRequest;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.traceapi.TraceWebService;
import com.wenqu.ai.vo.trace.TraceChatDetailVo;
import com.wenqu.ai.vo.trace.TraceDismissVo;
import com.wenqu.ai.vo.trace.TraceLabelVo;
import com.wenqu.ai.vo.trace.TraceOverviewVo;
import com.wenqu.ai.vo.trace.TracePageVo;
import com.wenqu.ai.vo.trace.TracePoolPageVo;
import com.wenqu.ai.vo.trace.TraceSampleResultVo;
import com.wenqu.ai.vo.trace.TraceStatsVo;
import com.wenqu.ai.vo.trace.TraceWorkflowDetailVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 执行 Trace 与运营闭环：本类只做 HTTP 路由与 DTO 绑定；逻辑在 service.traceapi.TraceWebService。 */
@RestController
@RequestMapping("/api/ai/trace")
@RequiredArgsConstructor
@Tag(name = "执行 Trace", description = "统一执行视图（对话 + 工作流）与线上采样回流评测集（P1 运营闭环）")
public class TraceController {

    private final TraceWebService webService;

    @Operation(summary = "执行列表", description = "kind=chat 对话 / workflow 工作流（两类各自分页）。"
            + "筛选：keyword 关键词、hasCitation 有无引用（对话）、rating 评分 1/0（对话）、days 最近 N 天（0=不限）、agentId 智能体")
    @Permission("trace:read")
    @GetMapping("/list")
    public ResultJson<TracePageVo> list(@RequestParam(value = "kind", defaultValue = "chat") String kind,
                           @RequestParam(value = "page", defaultValue = "1") int page,
                           @RequestParam(value = "size", defaultValue = "20") int size,
                           @RequestParam(value = "keyword", required = false) String keyword,
                           @RequestParam(value = "hasCitation", required = false) Integer hasCitation,
                           @RequestParam(value = "rating", required = false) Integer rating,
                           @RequestParam(value = "days", defaultValue = "0") Integer days,
                           @RequestParam(value = "agentId", required = false) String agentId) {
        return webService.list(kind, page, size, keyword, hasCitation, rating, days, agentId);
    }

    @Operation(summary = "对话型详情", description = "日志 + 回答消息全过程（sources/toolCalls/tokens/timeline）+ 反馈 + 采样状态；"
            + "存量行（无 message_id 关联）为摘要视图")
    @Permission("trace:read")
    @GetMapping("/chat/{id}")
    public ResultJson<TraceChatDetailVo> chatDetail(@PathVariable("id") String id) {
        return webService.chatDetail(id);
    }

    @Operation(summary = "工作流型详情", description = "run 全量（含节点级 node_traces）+ 工作流名")
    @Permission("trace:read")
    @GetMapping("/workflow/{runId}")
    public ResultJson<TraceWorkflowDetailVo> workflowDetail(@PathVariable("runId") String runId) {
        return webService.workflowDetail(runId);
    }

    @Operation(summary = "采样池列表", description = "status=pending/labeled/dismissed/all")
    @Permission("trace:read")
    @GetMapping("/pool")
    public ResultJson<TracePoolPageVo> pool(@RequestParam(value = "status", defaultValue = "pending") String status,
                           @RequestParam(value = "page", defaultValue = "1") int page,
                           @RequestParam(value = "size", defaultValue = "20") int size) {
        return webService.pool(status, page, size);
    }

    @Operation(summary = "标注并回流评测集", description = "body: {knowledgeIds:[知识块ID...], note?}——期望命中的知识块至少 1 个，"
            + "回流走评测集 addCase（版本化机制不变），成功才置 labeled")
    @Permission("trace:manage")
    @PostMapping("/pool/{id}/label")
    public ResultJson<TraceLabelVo> label(@PathVariable("id") String id, @RequestBody TraceLabelRequest body) {
        return webService.label(id, body);
    }

    @Operation(summary = "忽略样本", description = "不回流，置 dismissed")
    @Permission("trace:manage")
    @PostMapping("/pool/{id}/dismiss")
    public ResultJson<TraceDismissVo> dismiss(@PathVariable("id") String id) {
        return webService.dismiss(id);
    }

    @Operation(summary = "手动触发一次采样", description = "与定时任务同一逻辑（差评必采 + 无引用/随机按配置数量），幂等可重复点")
    @Permission("trace:manage")
    @PostMapping("/sample/run")
    public ResultJson<TraceSampleResultVo> sampleNow() {
        return webService.sampleNow();
    }

    @Operation(summary = "采样池概览", description = "各状态计数 + 最近入池时间（看板小卡与漏斗数据源）")
    @Permission("trace:read")
    @GetMapping("/stats")
    public ResultJson<TraceStatsVo> stats() {
        return webService.stats();
    }

    @Operation(summary = "执行记录指标条",
            description = "按最近 N 天聚合：总执行 / 成功率 / P95 耗时 / 无引用占比，以及每日趋势（对话量、工作流量、成功率）")
    @Permission("trace:read")
    @GetMapping("/overview")
    public ResultJson<TraceOverviewVo> overview(@RequestParam(value = "days", defaultValue = "7") Integer days) {
        return webService.overview(days);
    }
}
