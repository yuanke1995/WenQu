package com.wenqu.ai.controller;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.WorkflowApprovalRequest;
import com.wenqu.ai.dto.WorkflowAutomationRequest;
import com.wenqu.ai.dto.WorkflowBatchRequest;
import com.wenqu.ai.dto.WorkflowPublishRequest;
import com.wenqu.ai.dto.WorkflowRunRequest;
import com.wenqu.ai.dto.WorkflowSaveRequest;
import com.wenqu.ai.dto.WorkflowValidateRequest;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.workflowapi.WorkflowWebService;
import com.wenqu.ai.vo.common.BatchResultVo;
import com.wenqu.ai.vo.workflow.WorkflowApprovalVo;
import com.wenqu.ai.vo.workflow.WorkflowAutomationVo;
import com.wenqu.ai.vo.workflow.WorkflowBriefVo;
import com.wenqu.ai.vo.workflow.WorkflowConfigDefaultsVo;
import com.wenqu.ai.vo.workflow.WorkflowExportVo;
import com.wenqu.ai.vo.workflow.WorkflowListVo;
import com.wenqu.ai.vo.workflow.WorkflowPublishVo;
import com.wenqu.ai.vo.workflow.WorkflowRollbackVo;
import com.wenqu.ai.vo.workflow.WorkflowRunVo;
import com.wenqu.ai.vo.workflow.WorkflowTemplateVo;
import com.wenqu.ai.vo.workflow.WorkflowUnpublishVo;
import com.wenqu.ai.vo.workflow.WorkflowValidateVo;
import com.wenqu.ai.vo.workflow.WorkflowVersionVo;
import com.wenqu.ai.vo.workflow.WorkflowVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

/** 工作流管理接口：本类只做 HTTP 路由与请求 DTO 绑定；逻辑在 service.workflowapi.WorkflowWebService。 */
@RestController
@RequestMapping("/api/ai/workflow")
@RequiredArgsConstructor
@Tag(name = "工作流", description = "工作流定义：CRUD / DSL 校验与编译 dry-run / 调试运行与 trace（M1）")
public class WorkflowController {

    private final WorkflowWebService webService;

    @Operation(summary = "工作流列表", description = "返回本人创建的工作流（个人资产，谁建归谁），按更新时间倒序")
    @Permission("workflow:read")
    @GetMapping("/list")
    public ResultJson<WorkflowListVo> list() {
        return webService.list();
    }

    @Operation(summary = "工作流节点默认值", description = "检索节点低分门的内置默认值；"
            + "检索门留空时实际按命中块所属知识库的库级参数生效，画布仅展示未配置时的内置默认")
    @Permission("workflow:read")
    @GetMapping("/config-defaults")
    public ResultJson<WorkflowConfigDefaultsVo> configDefaults() {
        return webService.configDefaults();
    }

    @Operation(summary = "工作流详情", description = "含完整 DSL（画布加载即还原图形）；共享只读者也可加载（只读）。带 myPermission/mine")
    @Permission("workflow:read")
    @GetMapping("/{id}")
    public ResultJson<WorkflowVo> get(@PathVariable("id") String id) {
        return webService.get(id);
    }

    @Operation(summary = "新建工作流", description = "body: {name, description?, dsl}；DSL 必须通过结构校验（不收坏图）")
    @Permission("workflow:write")
    @PostMapping
    public ResultJson<WorkflowBriefVo> create(@RequestBody WorkflowSaveRequest body) {
        return webService.create(body);
    }

    @Operation(summary = "导出工作流", description = "{name, description, dsl}——备份 / 跨环境迁移 / 市场上架共用一份格式；需管理权")
    @Permission("workflow:export")
    @GetMapping("/{id}/export")
    public ResultJson<WorkflowExportVo> export(@PathVariable("id") String id) {
        return webService.export(id);
    }

    @Operation(summary = "导入工作流", description = "body: {name?, description?, dsl}（与导出同格式，可来自导出文件或手写 DSL）；"
            + "创建为自己的草稿，名称留空时取「导入的工作流」")
    @Permission("workflow:write")
    @PostMapping("/import")
    public ResultJson<WorkflowBriefVo> importDsl(@RequestBody WorkflowSaveRequest body) {
        return webService.importDsl(body);
    }

    @Operation(summary = "更新工作流", description = "body: {name?, description?, dsl?}；只传要改的字段，dsl 变更会重新校验")
    @Permission("workflow:write")
    @PutMapping("/{id}")
    public ResultJson<WorkflowBriefVo> update(@PathVariable("id") String id, @RequestBody WorkflowSaveRequest body) {
        return webService.update(id, body);
    }

    @Operation(summary = "删除工作流", description = "只删本人的；运行记录保留（回放/审计价值独立于定义）")
    @Permission("workflow:delete")
    @DeleteMapping("/{id}")
    public ResultJson<WorkflowBriefVo> delete(@PathVariable("id") String id) {
        return webService.delete(id);
    }

    @Operation(summary = "批量删除工作流", description = "body: {ids:[...]}；仅本人创建的可删；"
            + "返回 {succeeded:[id], failed:[{id,name,error}]}（部分成功是批量固有语义，失败条目逐条带原因）")
    @Permission("workflow:delete")
    @PostMapping("/batch-delete")
    public ResultJson<BatchResultVo> batchDelete(@RequestBody WorkflowBatchRequest body) {
        return webService.batchDelete(body);
    }

    @Operation(summary = "批量发布工作流", description = "body: {ids:[...], note?}；逐条走单条发布语义"
            + "（草稿校验 → 版本号递增 → 冻结）；校验不过的条目进 failed 带原因")
    @Permission("workflow:publish")
    @PostMapping("/batch-publish")
    public ResultJson<BatchResultVo> batchPublish(@RequestBody WorkflowBatchRequest body) {
        return webService.batchPublish(body);
    }

    @Operation(summary = "批量下线工作流", description = "body: {ids:[...]}；逐条已发布 → 草稿；"
            + "非已发布条目进 failed 带原因（不静默跳过）")
    @Permission("workflow:publish")
    @PostMapping("/batch-unpublish")
    public ResultJson<BatchResultVo> batchUnpublish(@RequestBody WorkflowBatchRequest body) {
        return webService.batchUnpublish(body);
    }

    @Operation(summary = "发布工作流", description = "把当前草稿 DSL 发布为新版本（版本号递增）；发布后草稿继续可改，"
            + "已发布版本的行为被冻结——API 触发与智能体绑定跑的都是已发布版本。body: {note?}（发布说明）")
    @Permission("workflow:publish")
    @PostMapping("/{id}/publish")
    public ResultJson<WorkflowPublishVo> publish(@PathVariable("id") String id,
                              @RequestBody(required = false) WorkflowPublishRequest body) {
        return webService.publish(id, body);
    }

    @Operation(summary = "下线工作流", description = "已发布 → 草稿：外部 API 触发与智能体绑定随即不可用；版本历史保留")
    @Permission("workflow:publish")
    @PostMapping("/{id}/unpublish")
    public ResultJson<WorkflowUnpublishVo> unpublish(@PathVariable("id") String id) {
        return webService.unpublish(id);
    }

    @Operation(summary = "版本历史", description = "新→旧：版本号/说明/发布者/时间/current（是否为当前发布版本）")
    @Permission("workflow:read")
    @GetMapping("/{id}/versions")
    public ResultJson<List<WorkflowVersionVo>> versions(@PathVariable("id") String id) {
        return webService.versions(id);
    }

    @Operation(summary = "回滚到指定版本", description = "以该版本 DSL 再发一版（版本号递增，历史不被改写）")
    @Permission("workflow:write")
    @PostMapping("/{id}/rollback/{version}")
    public ResultJson<WorkflowRollbackVo> rollback(@PathVariable("id") String id,
        @PathVariable("version") int version) {
        return webService.rollback(id, version);
    }

    @Operation(summary = "DSL 校验 + 编译 dry-run", description = "body: {dsl}；返回 errors（结构问题逐条）/"
            + " compiled（翻译层是否吃下）/ nodeCount / edgeCount。画布实时校验与保存前校验共用")
    @Permission("workflow:write")
    @PostMapping("/validate")
    public ResultJson<WorkflowValidateVo> validate(@RequestBody WorkflowValidateRequest body) {
        return webService.validate(body);
    }

    @Operation(summary = "调试运行（默认同步；async=true 异步）", description = "body: {inputs?,"
            + " async?}（开始节点入参，{{start.key}} 取值来源）。"
            + "同步（默认）：本次请求内跑完并返回终态 run，失败不抛 500——返回 status=failed 的 run（error + node_traces 可定位问题节点）。"
            + "异步（async=true）：创建即返回 status=queued 的 run，实际执行在派发池；前端订阅 /run/{runId}/stream 边跑边亮，"
            + "队列满会直接失败（workflow.runQueueCapacity）。执行前 fail-fast：必填入参缺失 / llm 节点模型不可用直接报错；"
            + "每次运行锁定当时 DSL 快照，改画布不影响历史回放")
    @Permission("workflow:run")
    @PostMapping("/{id}/run")
    public ResultJson<WorkflowRunVo> run(@PathVariable("id") String id,
        @RequestBody(required = false) WorkflowRunRequest body) {
        return webService.run(id, body);
    }

    @Operation(summary = "运行进度流（SSE）", description = "第 2 期：订阅某次运行的实时进度——节点完成推 trace 事件、"
            + "状态迁移推 status 事件、收口推 done 事件（带终态 run 全量）后关流；订阅瞬间先回放 snapshot（当前状态 + 已产生 trace），"
            + "断线重连不丢时间线；已终态则回放后立即关闭")
    @Permission("workflow:run")
    @GetMapping(value = "/{id}/run/{runId}/stream", produces = "text/event-stream;charset=UTF-8")
    public SseEmitter runStream(@PathVariable("id") String id, @PathVariable("runId") String runId) {
        return webService.runStream(id, runId);
    }

    @Operation(summary = "取消排队中的运行", description = "第 2 期：仅 status=queued 的运行可取消（条件更新 queued→failed，"
            + "与任务启动的 queued→running 互斥）；已在运行 / 已结束报错——运行中的 LLM/HTTP 节点无法安全打断")
    @Permission("workflow:run")
    @PostMapping("/{id}/run/{runId}/cancel")
    public ResultJson<WorkflowRunVo> cancelRun(@PathVariable("id") String id, @PathVariable("runId") String runId) {
        return webService.cancelRun(id, runId);
    }

    @Operation(summary = "运行记录列表", description = "最近 50 条（新→旧）：状态/触发方式/耗时/错误摘要；trace 详情见单条接口")
    @Permission("workflow:read")
    @GetMapping("/{id}/run/list")
    public ResultJson<List<WorkflowRunVo>> runList(@PathVariable("id") String id) {
        return webService.runList(id);
    }

    @Operation(summary = "运行记录详情", description = "含完整 node_traces（每节点 status/输入输出摘要/耗时/token）与 inputs/outputs")
    @Permission("workflow:read")
    @GetMapping("/{id}/run/{runId}")
    public ResultJson<WorkflowRunVo> runDetail(@PathVariable("id") String id, @PathVariable("runId") String runId) {
        return webService.runDetail(id, runId);
    }

    @Operation(summary = "人工审核：待审批信息", description = "run 处于 waiting_approval 时返回审批卡内容（prompt/超时/挂起时刻）；无待审批返回 null")
    @Permission("workflow:approve")
    @GetMapping("/{id}/run/{runId}/approval")
    public ResultJson<WorkflowApprovalVo> pendingApproval(@PathVariable("id") String id,
        @PathVariable("runId") String runId) {
        return webService.pendingApproval(id, runId);
    }

    @Operation(summary = "人工审核：裁决并恢复续跑", description = "body: {approved: true|false}。仅运行发起人可裁决；"
            + "按挂起快照恢复执行（已完成节点短路回放，不重复消耗 LLM 调用），本次请求内同步跑完并返回终态 run；"
            + "批准走 approve 分支、拒绝走 reject 分支")
    @Permission("workflow:approve")
    @PostMapping("/{id}/run/{runId}/approval")
    public ResultJson<WorkflowRunVo> resolveApproval(@PathVariable("id") String id, @PathVariable("runId") String runId,
                                      @RequestBody WorkflowApprovalRequest body) {
        return webService.resolveApproval(id, runId, body);
    }

    @Operation(summary = "内置模板库", description = "M5：内置工作流模板清单（检索问答 / 并行多视角 / 审核流水线）；"
            + "dsl 字段可直接作为新建接口的 dsl 入参（选用即创建并进画布），llm 节点 modelRef 留空走个人默认模型")
    @Permission("workflow:read")
    @GetMapping("/templates")
    public ResultJson<List<WorkflowTemplateVo>> templates() {
        return webService.templates();
    }

    @Operation(summary = "委派编排转工作流", description = "M5：把智能体的委派编排（subAgentIds 并行委派）一键转成工作流并创建——"
            + "start 扇出子智能体节点并行作答 → 模板节点聚合 → LLM 总结 → 结束；主智能体与全部子智能体须对当前用户可读，"
            + "未配置委派的智能体报错。返回新建的工作流")
    @Permission("workflow:write")
    @PostMapping("/from-agent/{agentId}")
    public ResultJson<WorkflowBriefVo> fromAgent(@PathVariable("agentId") String agentId) {
        return webService.fromAgent(agentId);
    }

    @Operation(summary = "失败检查点续跑", description = "M5：对 failed/timeout 且带检查点快照的运行从失败点续跑——"
            + "按 run 锁定的 DSL 快照恢复执行，已成功节点短路回放（不重复消耗 LLM 调用），仅失败节点及其下游真正执行；"
            + "仅运行发起人可续跑；本次请求内同步跑完并返回终态 run。无快照（失败在首个节点前）时报错引导直接重跑")
    @Permission("workflow:run")
    @PostMapping("/{id}/run/{runId}/resume")
    public ResultJson<WorkflowRunVo> resume(@PathVariable("id") String id, @PathVariable("runId") String runId) {
        return webService.resume(id, runId);
    }

    @Operation(summary = "自动化配置（定时 + 回调）", description = "定时 cron（5 段）+ 时区 + 开关 + 回调地址/密钥；"
            + "定时只跑已发布版本，未发布时触发会被跳过。回调密钥只回是否已设置（不回明文）")
    @Permission("workflow:read")
    @GetMapping("/{id}/automation")
    public ResultJson<WorkflowAutomationVo> automation(@PathVariable("id") String id) {
        return webService.automation(id);
    }

    @Operation(summary = "保存自动化配置", description = "body: {scheduleEnabled, cron, timezone,"
            + " callbackUrl, callbackSecret}；"
            + "仅管理权可改；启用定时需已填 cron；回调地址限 http/https 且不得指向内网")
    @Permission("workflow:write")
    @PutMapping("/{id}/automation")
    public ResultJson<WorkflowAutomationVo> saveAutomation(@PathVariable("id") String id,
                                     @RequestBody(required = false) WorkflowAutomationRequest body) {
        return webService.saveAutomation(id, body);
    }

    @Operation(summary = "立即触发定时运行", description = "手动跑一次定时任务（跑已发布版本，trigger=schedule）；"
            + "同步返回终态 run 便于直接看 trace；未发布时报错")
    @Permission("workflow:run")
    @PostMapping("/{id}/schedule/run-now")
    public ResultJson<WorkflowRunVo> runScheduleNow(@PathVariable("id") String id) {
        return webService.runScheduleNow(id);
    }
}
