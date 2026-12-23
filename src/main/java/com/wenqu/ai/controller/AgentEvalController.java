package com.wenqu.ai.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.dto.AgentEvalBaselineRequest;
import com.wenqu.ai.dto.AgentEvalCasesRequest;
import com.wenqu.ai.dto.AgentEvalGateRequest;
import com.wenqu.ai.dto.AgentEvalGenerateRequest;
import com.wenqu.ai.dto.AgentEvalRunRequest;
import com.wenqu.ai.dto.AgentEvalSuiteRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.agentevalapi.AgentEvalWebService;
import com.wenqu.ai.service.task.TaskChannels;
import com.wenqu.ai.service.task.TaskEventHub;
import com.wenqu.ai.vo.agenteval.AgentEvalBaselineVo;
import com.wenqu.ai.vo.agenteval.AgentEvalCancelVo;
import com.wenqu.ai.vo.agenteval.AgentEvalCaseMutationVo;
import com.wenqu.ai.vo.agenteval.AgentEvalCompareVo;
import com.wenqu.ai.vo.agenteval.AgentEvalGateVo;
import com.wenqu.ai.vo.agenteval.AgentEvalGenerateVo;
import com.wenqu.ai.vo.agenteval.AgentEvalRunDetailVo;
import com.wenqu.ai.vo.agenteval.AgentEvalRunPageVo;
import com.wenqu.ai.vo.agenteval.AgentEvalRunVo;
import com.wenqu.ai.vo.agenteval.AgentEvalSuiteDetailVo;
import com.wenqu.ai.vo.agenteval.AgentEvalSuiteVo;
import com.wenqu.ai.vo.agenteval.AgentEvalSummaryVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * 智能体评测与发布门禁。
 * <p>本类只做 HTTP 路由与请求 DTO 绑定；逻辑在 service.agentevalapi.AgentEvalWebService。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/agent-eval")
@RequiredArgsConstructor
@Tag(name = "智能体评测", description = "评测集管理、回归运行、门禁状态与版本对比")
public class AgentEvalController {

    private final AgentEvalWebService webService;
    private final TaskEventHub taskEventHub;

    @Operation(summary = "评测总览", description = "可见智能体逐行门禁状态 + 汇总统计 + 近 6 周通过率趋势 + 最近回归")
    @Permission("agentEval:read")
    @GetMapping("/summary")
    public ResultJson<AgentEvalSummaryVo> summary() {
        return webService.summary();
    }

    @Operation(summary = "评测总览状态流", description = "运行终态推送，前端据此刷新总览而不再定时轮询")
    @Permission("agentEval:read")
    @GetMapping(value = "/summary/stream", produces = "text/event-stream;charset=UTF-8")
    public SseEmitter summaryStream() {
        return taskEventHub.subscribe(TaskChannels.AGENT_EVAL_SUMMARY);
    }

    @Operation(summary = "单次运行状态流", description = "按 runId 订阅逐题进度与终态")
    @Permission("agentEval:read")
    @GetMapping(value = "/runs/{runId}/stream", produces = "text/event-stream;charset=UTF-8")
    public SseEmitter runStream(@PathVariable("runId") String runId) {
        return taskEventHub.subscribe(TaskChannels.agentEvalRun(runId));
    }

    @Operation(summary = "套件与用例", description = "无套件时 suite 为 null（未评测态）")
    @Permission("agentEval:read")
    @GetMapping("/agents/{agentId}/suite")
    public ResultJson<AgentEvalSuiteDetailVo> suite(@PathVariable("agentId") String agentId) {
        return webService.suite(agentId);
    }

    @Operation(summary = "创建/更新套件设置", description = "门槛、单条通过分、启停、名称；一个智能体一个套件，重复调用即更新")
    @Permission("agentEval:write")
    @PostMapping("/agents/{agentId}/suite")
    public ResultJson<AgentEvalSuiteVo> saveSuite(@PathVariable("agentId") String agentId,
                                @RequestBody(required = false) AgentEvalSuiteRequest body) {
        return webService.saveSuite(agentId, body);
    }

    @Operation(summary = "批量维护用例", description = "body: {add:[{question,expectedKnowledgeIds,"
            + "expectedDocIds,note,tags}],update:[{id,...}],delete:[id]}")
    @Permission("agentEval:write")
    @PostMapping("/agents/{agentId}/cases")
    public ResultJson<AgentEvalCaseMutationVo> mutateCases(@PathVariable("agentId") String agentId,
                                  @RequestBody(required = false) AgentEvalCasesRequest body) {
        return webService.mutateCases(agentId, body);
    }

    @Operation(summary = "从会话采样生成用例", description = "body: {count, onlyBad}；差评轮次优先，问题+该轮实际引用作为期望引用，同问题去重")
    @Permission("agentEval:write")
    @PostMapping("/agents/{agentId}/cases/generate")
    public ResultJson<AgentEvalGenerateVo> generateCases(@PathVariable("agentId") String agentId,
                                    @RequestBody(required = false) AgentEvalGenerateRequest body) {
        return webService.generateCases(agentId, body);
    }

    @Operation(summary = "启动回归", description = "body: {caseIds?, trigger?, allowSideEffects?,"
            + " revision?}；默认跑全部启用用例；revision 非空按历史版本快照执行（不改线上配置）；评测只读（需人工确认的工具自动拒绝）")
    @Permission("agentEval:write")
    @PostMapping("/agents/{agentId}/runs")
    public ResultJson<AgentEvalRunVo> startRun(@PathVariable("agentId") String agentId,
                               @RequestBody(required = false) AgentEvalRunRequest body) {
        return webService.startRun(agentId, body);
    }

    @Operation(summary = "运行历史", description = "分页；page 默认 1，size 默认 20 上限 100")
    @Permission("agentEval:read")
    @GetMapping("/agents/{agentId}/runs")
    public ResultJson<AgentEvalRunPageVo> runs(@PathVariable("agentId") String agentId,
                           @RequestParam(value = "page", defaultValue = "1") int page,
                           @RequestParam(value = "size", defaultValue = "20") int size) {
        return webService.runs(agentId, page, size);
    }

    @Operation(summary = "运行详情", description = "运行行 + 逐条结果 + 期望引用标题对照；running 时前端按 done/total 展示进度")
    @Permission("agentEval:read")
    @GetMapping("/runs/{runId}")
    public ResultJson<AgentEvalRunDetailVo> run(@PathVariable("runId") String runId) {
        return webService.run(runId);
    }

    @Operation(summary = "取消运行", description = "置取消标记并叫停在跑用例；已完成用例结果保留")
    @Permission("agentEval:write")
    @PostMapping("/runs/{runId}/cancel")
    public ResultJson<AgentEvalCancelVo> cancelRun(@PathVariable("runId") String runId) {
        return webService.cancelRun(runId);
    }

    @Operation(summary = "设为基线", description = "把指定成功运行设为该智能体「较上版」的比较锚点；body: {runId}")
    @Permission("agentEval:write")
    @PostMapping("/agents/{agentId}/set-baseline")
    public ResultJson<AgentEvalBaselineVo> setBaselineOfAgent(@PathVariable("agentId") String agentId,
                                         @RequestBody(required = false) AgentEvalBaselineRequest body) {
        return webService.setBaseline(agentId, body);
    }

    @Operation(summary = "两次运行对比", description = "A/B 逐用例对比：变好/变差/仅B失败/持平，结论与逐题变化清单")
    @Permission("agentEval:read")
    @GetMapping("/agents/{agentId}/compare")
    public ResultJson<AgentEvalCompareVo> compare(@PathVariable("agentId") String agentId,
                              @RequestParam("runA") String runA,
                              @RequestParam("runB") String runB) {
        return webService.compare(agentId, runA, runB);
    }

    @Operation(summary = "门禁状态", description = "五态：none/unevaluated/changed/running/pass/below；编辑器与列表同源判据")
    @Permission("agentEval:read")
    @GetMapping("/agents/{agentId}/gate")
    public ResultJson<AgentEvalGateVo> gate(@PathVariable("agentId") String agentId) {
        return webService.gate(agentId);
    }

    @Operation(summary = "保存前检查", description = "body = 智能体保存 payload（原样透传）；返回门禁状态 + 本次保存的字段级变更清单，不落任何数据")
    @Permission("agentEval:write")
    @PostMapping("/agents/{agentId}/gate")
    public ResultJson<AgentEvalGateVo> gateCheck(@PathVariable("agentId") String agentId,
                                @RequestBody(required = false) AgentEvalGateRequest payload) {
        return webService.gateCheck(agentId, payload);
    }
}
