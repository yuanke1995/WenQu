package com.wenqu.ai.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.dto.OpenRunApprovalRequest;
import com.wenqu.ai.dto.OpenRunCreateRequest;
import com.wenqu.ai.dto.OpenRunSteerRequest;
import com.wenqu.ai.openapi.OpenApi;
import com.wenqu.ai.openapi.OpenApiScopes;
import com.wenqu.ai.service.openrunapi.OpenRunWebService;
import com.wenqu.ai.vo.protocol.OpenRunApprovalVo;
import com.wenqu.ai.vo.protocol.OpenRunArtifactsVo;
import com.wenqu.ai.vo.protocol.OpenRunSteerVo;
import com.wenqu.ai.vo.protocol.OpenRunStopVo;
import com.wenqu.ai.vo.protocol.OpenRunView;
import lombok.RequiredArgsConstructor;

/**
 * A 期 run 原语：建轮 / 状态 / 事件流 / 审批 / 产物 / 插话 / 停止。
 * <p>本类只做 HTTP 路由与请求 DTO 绑定；Key scope、限流与请求编排在 service.openrunapi.OpenRunWebService。
 */
@RestController
@RequiredArgsConstructor
public class OpenRunController {

    private final OpenRunWebService webService;

    @OpenApi(scope = OpenApiScopes.RUNS_WRITE, summary = "创建一次智能体运行（run）")
    @PostMapping("/api/ai/v1/agents/{agentId}/runs")
    public OpenRunView create(@PathVariable("agentId") String agentId,
                                      @RequestBody(required = false) OpenRunCreateRequest body,
                                      HttpServletRequest request) {
        return webService.create(agentId, body, request);
    }

    @OpenApi(scope = OpenApiScopes.RUNS_READ, summary = "查询运行状态与输出（与 run.done 同口径）")
    @GetMapping("/api/ai/v1/runs/{id}")
    public OpenRunView detail(@PathVariable("id") String id, HttpServletRequest request) {
        return webService.detail(id, request);
    }

    @OpenApi(scope = OpenApiScopes.RUNS_READ, summary = "SSE 事件流（Last-Event-ID 续传，seq 连续）")
    @GetMapping(value = "/api/ai/v1/runs/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events(@PathVariable("id") String id,
                             @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId,
                             HttpServletRequest request) {
        return webService.events(id, lastEventId, request);
    }

    /** 审批：请求体带 approvalId（见 approval.required 事件）+ 统一 decision */
    @OpenApi(scope = OpenApiScopes.RUNS_WRITE, summary = "提交审批卡（approve/reject/revise/supersede/answer/ignore）")
    @PostMapping("/api/ai/v1/runs/{id}/approvals")
    public OpenRunApprovalVo approve(@PathVariable("id") String id,
                                       @RequestBody(required = false) OpenRunApprovalRequest body,
                                       HttpServletRequest request) {
        return webService.approve(id, body, request);
    }

    /** 产物：只回本次 run 的可下载项，签名 URL 当场换发（1 小时） */
    @OpenApi(scope = OpenApiScopes.RUNS_READ, summary = "列出本次运行的可下载产物（含签名 URL）")
    @GetMapping("/api/ai/v1/runs/{id}/artifacts")
    public OpenRunArtifactsVo artifacts(@PathVariable("id") String id, HttpServletRequest request) {
        return webService.artifacts(id, request);
    }

    /** 插话：v1 只接纯文本，框架收下才落库 */
    @OpenApi(scope = OpenApiScopes.RUNS_WRITE, summary = "运行中插话（纯文本，框架收下才落库）")
    @PostMapping("/api/ai/v1/runs/{id}/steer")
    public OpenRunSteerVo steer(@PathVariable("id") String id,
                                     @RequestBody(required = false) OpenRunSteerRequest body,
                                     HttpServletRequest request) {
        return webService.steer(id, body, request);
    }

    /** 停止：幂等；终态由随后到达的 done 收成 stopped */
    @OpenApi(scope = OpenApiScopes.RUNS_WRITE, summary = "停止运行（幂等，终态收成 stopped）")
    @PostMapping("/api/ai/v1/runs/{id}/stop")
    public OpenRunStopVo stop(@PathVariable("id") String id, HttpServletRequest request) {
        return webService.stop(id, request);
    }
}
