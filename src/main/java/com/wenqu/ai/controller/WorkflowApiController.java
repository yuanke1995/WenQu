package com.wenqu.ai.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.WorkflowRunApiRequest;
import com.wenqu.ai.dto.WorkflowWebhookRequest;
import com.wenqu.ai.openapi.OpenApi;
import com.wenqu.ai.openapi.OpenApiScopes;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.workflowapi.WorkflowApiWebService;
import com.wenqu.ai.vo.workflow.WorkflowApiRunVo;
import com.wenqu.ai.vo.workflow.WorkflowWebhookVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * 对外工作流 API（M4）：持 API Key 的外部系统触发已发布工作流。
 * <p>本类只做 HTTP 路由与请求 DTO 绑定；scope 校验与 run 视图拼装在 service.workflowapi.WorkflowApiWebService。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/v1/workflows")
@RequiredArgsConstructor
@Tag(name = "工作流开放接口", description = "外部系统持 API Key 触发已发布工作流（M4）")
public class WorkflowApiController {

    private final WorkflowApiWebService webService;

    @Operation(summary = "触发运行（同步）", description = "body: {inputs?}（开始节点入参，对应 {{start.key}}）。"
            + "跑的是<b>已发布版本</b>的 DSL（草稿改动不影响），返回 run 全量信息："
            + "status / outputs（结束节点出参）/ nodeTraces（节点级输入输出与耗时）/ durationMs。"
            + "失败不抛 500——返回 status=failed 的 run，error 与 trace 可定位失败节点。")
    @Permission("workflow:api")
    @OpenApi(scope = OpenApiScopes.WORKFLOW_RUN, summary = "触发已发布工作流")
    @PostMapping("/{id}/run")
    public ResultJson<WorkflowApiRunVo> run(@PathVariable("id") String id,
                                            @RequestBody(required = false) WorkflowRunApiRequest body,
                          HttpServletRequest request) {
        return webService.run(id, body, request);
    }

    @Operation(summary = "查询运行结果", description = "按 runId 查本次运行的状态与结果（触发方与归属一致的才可见）；"
            + "用于外部系统异步核对（同步触发已直接返回，此接口供补查/回溯）")
    @Permission("workflow:api")
    @OpenApi(scope = OpenApiScopes.WORKFLOW_RUN, summary = "查询工作流运行结果")
    @GetMapping("/{id}/run/{runId}")
    public ResultJson<WorkflowApiRunVo> runDetail(@PathVariable("id") String id, @PathVariable("runId") String runId,
                                HttpServletRequest request) {
        return webService.runDetail(id, runId, request);
    }

    @Operation(summary = "Webhook 入站触发", description = "按令牌触发已发布工作流（自动化弹窗里复制完整地址）："
            + "请求体 JSON 整体作为开始节点入参（{{start.key}} 取值来源），异步执行立即返回 {runId, status}；"
            + "队列满报「运行队列已满」可稍后重试")
    @OpenApi(summary = "Webhook 入站触发（令牌即凭据）", keyAccessible = false)
    @PostMapping("/webhook/{token}")
    public ResultJson<WorkflowWebhookVo> webhook(@PathVariable("token") String token,
                              @RequestBody(required = false) WorkflowWebhookRequest body) {
        return webService.webhook(token, body);
    }
}
