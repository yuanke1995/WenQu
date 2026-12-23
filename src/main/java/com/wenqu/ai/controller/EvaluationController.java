package com.wenqu.ai.controller;

import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.dto.EvalCaseQuery;
import com.wenqu.ai.dto.EvalAddCaseRequest;
import com.wenqu.ai.dto.EvalAnswerRunRequest;
import com.wenqu.ai.dto.EvalExemptGateRequest;
import com.wenqu.ai.dto.EvalFollowupRequest;
import com.wenqu.ai.dto.EvalGenerateRequest;
import com.wenqu.ai.dto.EvalRunRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.eval.RetrievalEvaluationService;
import com.wenqu.ai.service.task.TaskChannels;
import com.wenqu.ai.service.task.TaskEventHub;
import com.wenqu.ai.service.evalapi.EvaluationCatalogFacade;
import com.wenqu.ai.service.evalapi.EvaluationRunFacade;
import com.wenqu.ai.service.evalapi.EvaluationSyncRunFacade;
import com.wenqu.ai.vo.eval.EvalAnswerStatusVo;
import com.wenqu.ai.vo.eval.EvalBaselineVo;
import com.wenqu.ai.vo.eval.EvalCancelVo;
import com.wenqu.ai.vo.eval.EvalCaseMutationVo;
import com.wenqu.ai.vo.eval.EvalCasePageVo;
import com.wenqu.ai.vo.eval.EvalCompareVo;
import com.wenqu.ai.vo.eval.EvalExportCasesVo;
import com.wenqu.ai.vo.eval.EvalExportRunVo;
import com.wenqu.ai.vo.eval.EvalFollowupVo;
import com.wenqu.ai.vo.eval.EvalGenerateResultVo;
import com.wenqu.ai.vo.eval.EvalOverviewVo;
import com.wenqu.ai.vo.eval.EvalRegressionVo;
import com.wenqu.ai.vo.eval.EvalResultsPageVo;
import com.wenqu.ai.vo.eval.EvalRunDetailVo;
import com.wenqu.ai.vo.eval.EvalRunPageVo;
import com.wenqu.ai.vo.eval.EvalRunStartVo;
import com.wenqu.ai.vo.eval.EvalSetVo;
import com.wenqu.ai.vo.eval.EvalStartedVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * 检索评估：评估集 / 用例 / 参数组实验 / 答案质量 / 历史与灰度应用。
 * <p>
 * 本类只做 HTTP 路由与请求 DTO 绑定；编排在 service.evalapi 下三个服务。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/eval")
@RequiredArgsConstructor
@Tag(name = "检索评估", description = "评估集管理、参数组对比、运行历史、答案质量与灰度应用")
public class EvaluationController {

    private final EvaluationCatalogFacade catalogFacade;
    private final EvaluationRunFacade runFacade;
    private final EvaluationSyncRunFacade syncRunFacade;
    private final TaskEventHub taskEventHub;

    @Operation(summary = "检索评估总览", description = "健康度、最近运行、趋势、待处理题、评估集质量、自动体检与灰度应用状态")
    @Permission("eval:read")
    @GetMapping("/overview")
    public ResultJson<EvalOverviewVo> overview(@RequestParam(value = "scopeKbId", required = false) String scopeKbId) {
        return runFacade.overview(scopeKbId);
    }

    @Operation(summary = "评估集列表", description = "按创建时间倒序，包含历史版本；同一 scope 的最新版为当前评估集")
    @Permission("eval:read")
    @GetMapping("/sets")
    public ResultJson<List<EvalSetVo>> sets() {
        return catalogFacade.sets();
    }

    @Operation(summary = "读取当前评估集（兼容旧接口）")
    @Permission("eval:read")
    @GetMapping("/set")
    public ResultJson<RetrievalEvaluationService.EvalSet> getSet() {
        return catalogFacade.getSet();
    }

    @Operation(summary = "生成评估集", description = "从历史问答回放生成新版本；scopeKbId 非空时只保留该知识库的期望块")
    @Permission("eval:write")
    @PostMapping("/generate")
    public ResultJson<EvalGenerateResultVo> generate(@RequestBody(required = false) EvalGenerateRequest body) {
        return catalogFacade.generate(body);
    }

    @Operation(summary = "追问改写评估", description = "从指定会话回放「前文 + 追问」，对比改写开/关的 recall@5 与"
            + " MRR；maxCases 1~20，modelRef 缺省=不发起改写")
    @Permission("eval:write")
    @PostMapping("/followup")
    public ResultJson<EvalFollowupVo> followup(@RequestBody EvalFollowupRequest body) {
        return catalogFacade.followup(body);
    }

    @Operation(summary = "追加单条评估用例（差评回流）", description = "按问题去重，失效期望块自动剔除")
    @Permission("eval:write")
    @PostMapping("/case")
    public ResultJson<EvalCaseMutationVo> addCase(@RequestBody EvalAddCaseRequest body) {
        return catalogFacade.addCase(body);
    }

    @Operation(summary = "用例列表", description = "支持 all/miss/low/stale/unverified/verified/disabled 筛选与关键词搜索")
    @Permission("eval:read")
    @GetMapping("/cases")
    public ResultJson<EvalCasePageVo> cases(EvalCaseQuery query) {
        return runFacade.cases(query);
    }

    @Operation(summary = "新增用例")
    @Permission("eval:write")
    @PostMapping("/cases")
    public ResultJson<EvalCaseMutationVo> createCase(@RequestBody(required = false) JSONObject body) {
        return catalogFacade.createCase(body);
    }

    @Operation(summary = "编辑用例", description = "问题、期望块/文档、备注、标签、人工确认、启停用")
    @Permission("eval:write")
    @PatchMapping("/cases/{id}")
    public ResultJson<EvalCaseMutationVo> updateCase(@PathVariable("id") String id,
                                 @RequestBody(required = false) JSONObject body) {
        return catalogFacade.updateCase(id, body);
    }

    @Operation(summary = "删除用例")
    @Permission("eval:write")
    @DeleteMapping("/cases/{id}")
    public ResultJson<EvalCaseMutationVo> deleteCase(@PathVariable("id") String id) {
        return catalogFacade.deleteCase(id);
    }

    @Operation(summary = "导入用例", description = "body: {cases:[{question,expectedKnowledgeIds,"
            + "expectedDocIds,note,tags}]}，同问题跳过")
    @Permission("eval:write")
    @PostMapping("/cases/import")
    public ResultJson<EvalCaseMutationVo> importCases(@RequestBody(required = false) JSONObject body) {
        return catalogFacade.importCases(body);
    }

    @Operation(summary = "导出用例", description = "返回可再导入的 JSON 内容")
    @Permission("eval:read")
    @GetMapping("/cases/export")
    public ResultJson<EvalExportCasesVo> exportCases(@RequestParam(value = "setId", required = false) String setId) {
        return catalogFacade.exportCases(setId);
    }

    @Operation(summary = "失败样本回归预览",
            description = "body: {runId, group?, caseIds?}；返回将新建/打回归标/已在回归集/需修复的条目，不落库")
    @Permission("eval:read")
    @PostMapping("/regression/preview")
    public ResultJson<EvalRegressionVo> regressionPreview(@RequestBody(required = false) JSONObject body) {
        return catalogFacade.regressionPreview(body);
    }

    @Operation(summary = "失败样本纳入回归集",
            description = "body: {runId, group?, caseIds?}；同问题已存在只补「回归」标签，缺失时按快照新建")
    @Permission("eval:write")
    @PostMapping("/regression/cases")
    public ResultJson<EvalRegressionVo> regressionCases(@RequestBody(required = false) JSONObject body) {
        return catalogFacade.regressionCases(body);
    }

    @Operation(summary = "启动异步运行", description = "body: {setId?, caseIds?, groups:[...],"
            + " kList?, includeJudge?}；返回 runId 后轮询 /runs/{id}")
    @Permission("eval:write")
    @PostMapping("/runs")
    public ResultJson<EvalRunStartVo> startRun(@RequestBody(required = false) JSONObject body) {
        return runFacade.startRun(body);
    }

    @Operation(summary = "运行历史", description = "分页；含指标、组摘要、状态与基线标记")
    @Permission("eval:read")
    @GetMapping("/runs")
    public ResultJson<EvalRunPageVo> runs(@RequestParam(value = "page", defaultValue = "1") int page,
                           @RequestParam(value = "size", defaultValue = "20") int size,
                           @RequestParam(value = "setId", required = false) String setId) {
        return runFacade.runs(page, size, setId);
    }

    @Operation(summary = "运行详情", description = "运行行 + 组摘要 + 分群 + 进度 + 期望块标题对照")
    @Permission("eval:read")
    @GetMapping("/runs/{id}")
    public ResultJson<EvalRunDetailVo> runDetail(@PathVariable("id") String id) {
        return runFacade.runDetail(id);
    }

    @Operation(summary = "运行逐题结果", description = "按参数组分页；对比与明细共用")
    @Permission("eval:read")
    @GetMapping("/runs/{id}/results")
    public ResultJson<EvalResultsPageVo> runResults(@PathVariable("id") String id,
                                 @RequestParam(value = "group", required = false) String group,
                                 @RequestParam(value = "page", defaultValue = "1") int page,
                                 @RequestParam(value = "size", defaultValue = "100") int size) {
        return runFacade.runResults(id, group, page, size);
    }

    @Operation(summary = "取消运行")
    @Permission("eval:write")
    @PostMapping("/runs/{id}/cancel")
    public ResultJson<EvalCancelVo> cancelRun(@PathVariable("id") String id) {
        return runFacade.cancelRun(id);
    }

    @Operation(summary = "设为基线", description = "把指定成功运行设为该评估集的历史对比锚点")
    @Permission("eval:write")
    @PostMapping("/runs/{id}/baseline")
    public ResultJson<EvalBaselineVo> setBaseline(@PathVariable("id") String id) {
        return runFacade.setBaseline(id);
    }

    @Operation(summary = "两次运行对比", description = "逐题首个命中排名变化 + 改善/退化计数")
    @Permission("eval:read")
    @GetMapping("/runs/{id}/compare")
    public ResultJson<EvalCompareVo> compare(@PathVariable("id") String id,
                              @RequestParam("base") String base,
                              @RequestParam(value = "group", required = false) String group) {
        return runFacade.compare(id, base, group);
    }

    @Operation(summary = "人工豁免门禁", description = "body: {reason}；仅对被门禁阻断的运行生效，原因会留痕")
    @Permission("eval:write")
    @PostMapping("/runs/{id}/gate/exempt")
    public ResultJson<Map<String, Object>> exemptGate(@PathVariable("id") String id,
                                 @RequestBody(required = false) EvalExemptGateRequest body) {
        return runFacade.exemptGate(id, body);
    }

    @Operation(summary = "导出运行报告", description = "format=csv|md；返回 filename/content，由前端下载")
    @Permission("eval:read")
    @GetMapping("/runs/{id}/export")
    public ResultJson<EvalExportRunVo> exportRun(@PathVariable("id") String id,
                                @RequestParam(value = "format", defaultValue = "csv") String format) {
        return runFacade.exportRun(id, format);
    }

    @Operation(summary = "最近自动体检报告", description = "定时体检与手动触发共用；含指标、相对上期变化与红黄绿状态")
    @Permission("eval:read")
    @GetMapping("/last-report")
    public ResultJson<Map<String, Object>> getLastReport() {
        return catalogFacade.lastAutoReport();
    }

    @Operation(summary = "立即自动体检", description = "按当前线上参数跑全量评估集并落运行历史")
    @Permission("eval:write")
    @PostMapping("/run-auto")
    public ResultJson<Map<String, Object>> runAuto() {
        return runFacade.runAuto();
    }

    @Operation(summary = "启动答案级评测（异步）", description = "body: {caseCount, caseIds?}；每条两次模型调用，上限 50")
    @Permission("eval:write")
    @PostMapping("/answer/run")
    public ResultJson<EvalStartedVo> startAnswerEval(@RequestBody(required = false) EvalAnswerRunRequest body) {
        return catalogFacade.startAnswerEval(body);
    }

    @Operation(summary = "答案级评测进度与最近报告")
    @Permission("eval:read")
    @GetMapping("/answer/report")
    public ResultJson<EvalAnswerStatusVo> answerEvalStatus() {
        return catalogFacade.answerEvalStatus();
    }

    @Operation(summary = "答案级评测状态流", description = "SSE 推送 progress/done；连上先回 ready 供前端对账")
    @Permission("eval:read")
    @GetMapping(value = "/answer/stream", produces = "text/event-stream;charset=UTF-8")
    public SseEmitter answerEvalStream() {
        return taskEventHub.subscribe(TaskChannels.EVAL_ANSWER);
    }

    @Operation(summary = "检索评估运行状态流", description = "按 runId 订阅异步实验进度与完成事件")
    @Permission("eval:read")
    @GetMapping(value = "/runs/{runId}/stream", produces = "text/event-stream;charset=UTF-8")
    public SseEmitter evalRunStream(@PathVariable("runId") String runId) {
        return taskEventHub.subscribe(TaskChannels.evalRun(runId));
    }

    @Operation(summary = "同步运行评估（兼容旧接口）", description = "参数组对比；新前端使用 /runs 异步端点")
    @Permission("eval:write")
    @PostMapping("/run")
    public ResultJson<RetrievalEvaluationService.EvalResult> run(
            @RequestBody(required = false) EvalRunRequest body) {
        return syncRunFacade.run(body);
    }
}
