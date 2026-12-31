package com.wenqu.ai.service.workflow;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.user.UserConfigService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.util.TenantContext;
import com.wenqu.ai.vo.workflow.WorkflowConfigDefaultsVo;

/**
 * 运行记录的装配与 DSL 解析（从 {@link WorkflowService} 抽出）：
 * DSL 解析/编译闸、run 记录与运行上下文的构造、观测流挂钩、节点表单默认值。
 */
@Component
final class WorkflowRunAssembler {

    /** DSL 体积上限（含画布坐标；真实工作流几十 KB 封顶，512KB 已留足冗余） */
    private static final int MAX_DSL_CHARS = 512 * 1024;

    private final WorkflowEngine engine;
    private final ConfigService configService;
    private final UserConfigService userConfigService;
    private final WorkflowRunStreamService stream;
    private final WorkflowWorkspaceGuard projectGuard;

    WorkflowRunAssembler(WorkflowEngine engine, ConfigService configService,
                         UserConfigService userConfigService, WorkflowRunStreamService stream,
                         WorkflowWorkspaceGuard projectGuard) {
        this.engine = engine;
        this.configService = configService;
        this.userConfigService = userConfigService;
        this.stream = stream;
        this.projectGuard = projectGuard;
    }

    /** DSL 解析（JSON 语法错误包装成用户可读提示，fastjson2 的 offset 信息保留） */
    WorkflowDsl parseDsl(String dslText) {
        if (dslText == null || dslText.isBlank()){ throw new BizException("工作流定义不能为空"); }
        if (dslText.length() > MAX_DSL_CHARS){ throw new BizException("工作流定义超过体积上限（512KB）"); }
        try {
            return WorkflowDsl.parse(dslText);
        } catch (Exception e) {
            throw new BizException("工作流定义不是合法 JSON：" + e.getMessage());
        }
    }

    /**
     * 编译闸（保存/发布前 fail-loud）：结构校验管不到的「图不可编译」问题——典型如并行分支没有汇聚到
     * 同一节点——拖到运行时才炸，且框架报错指向两跳外的节点，用户没法自查。
     * 这里复用引擎编译（框架仍是唯一裁决者，不自建第二套汇聚分析），只把典型报错翻译成可操作的指引。
     */
    void assertCompilable(WorkflowDsl dsl) {
        try {
            engine.compile(dsl);
        } catch (BizException e) {
            // 引擎抛出的消息已带「图编译失败：」前缀，这里只做典型报错的指引翻译，不加第二层前缀
            String msg = e.getMessage() == null ? "" : e.getMessage();
            if (msg.contains("parallel")) {
                throw new BizException(msg
                        + "。并行分支必须在同一点汇聚：请把各分支的末尾连到同一个节点（例如接一个「模板转换」节点做多路聚合）");
            }
            throw new BizException(msg);
        }
    }

    String resolveWorkspaceId(String workspaceId) {
        return projectGuard.resolveWorkspaceId(workspaceId);
    }

    void assertWorkspaceActive(Workflow row) {
        projectGuard.assertWorkspaceActive(row);
    }

    void assertWorkspaceArchived(Workflow row, String scene) {
        projectGuard.assertWorkspaceArchived(row, scene);
    }

    /** 建运行记录参数包。 */
    record NewRunCmd(Workflow row, String dslText, String triggerType, String triggeredBy,
                     String apiKeyId, Integer version, String dslSource, Map<String, Object> inputs) {
    }

    /** 建运行上下文参数包（含嵌套深度）。 */
    record NewCtxCmd(String runId, WorkflowService.Principal p, Map<String, Object> inputs,
                     Consumer<String> tokenSink, Consumer<List<String>> imageSink, int wfDepth) {
    }

    /** 建运行记录（未落库；status 由调用方按同步/异步设定） */
    WorkflowRun newRun(NewRunCmd cmd) {
        Workflow row = cmd.row();
        String dslText = cmd.dslText();
        String triggerType = cmd.triggerType();
        String triggeredBy = cmd.triggeredBy();
        String apiKeyId = cmd.apiKeyId();
        Integer version = cmd.version();
        String dslSource = cmd.dslSource();
        Map<String, Object> inputs = cmd.inputs();
        WorkflowRun run = new WorkflowRun();
        String tenant = TenantContext.current();
        run.setTenantId(tenant == null || tenant.isBlank() ? TenantContext.DEFAULT_TENANT : tenant);
        run.setId(UUID.randomUUID().toString());
        run.setWorkflowId(row.getId());
        run.setWorkspaceId(row.getWorkspaceId());
        run.setDslSnapshot(dslText);   // 执行不可变：锁定本次运行用的 DSL（对齐 Coze run 语义）
        run.setTriggerType(triggerType);
        run.setTriggeredBy(triggeredBy);
        run.setApiKeyId(apiKeyId);
        run.setVersion(version);
        run.setDslSource(dslSource);
        run.setStatus("running");
        run.setInputs(JSON.toJSONString(inputs == null ? Map.of() : inputs));
        run.setStartedAt(LocalDateTime.now());
        return run;
    }

    /** 建运行上下文（trace 增量回调由调用方按需安装，见 {@code ctx.setTraceSink}） */
    WorkflowRunCtx newCtx(String runId, WorkflowService.Principal p, Map<String, Object> inputs,
                          Consumer<String> tokenSink, Consumer<List<String>> imageSink) {
        return newCtx(new NewCtxCmd(runId, p, inputs, tokenSink, imageSink, 0));
    }

    /** 全量重载：wfDepth 随 ctx 贯穿（子智能体节点的问答轮据此继续计数防环，见 runForAgent） */
    WorkflowRunCtx newCtx(NewCtxCmd cmd) {
        WorkflowService.Principal p = cmd.p();
        return new WorkflowRunCtx(cmd.runId(), p.uid(), p.departmentId(), p.role(),
                configService.currentOverrides(), userConfigService.overrides(p.uid()), cmd.inputs(),
                configService.getInt("workflow.maxSteps", ConfigDefaults.WORKFLOW_MAX_STEPS),
                cmd.tokenSink(), cmd.imageSink(),
                ConfigDefaults.WORKFLOW_TRACE_INPUT_MAX,
                ConfigDefaults.WORKFLOW_TRACE_OUTPUT_MAX,
                ConfigDefaults.WORKFLOW_TRACE_ERROR_MAX,
                cmd.wfDepth());
    }

    /** 审批/续跑用的运行上下文：与调试运行同一套全局取值口径。 */
    WorkflowRunCtx newResumeCtx(WorkflowRun run) {
        return new WorkflowRunCtx(run.getId(), RequestUser.uid(), RequestUser.departmentId(), RequestUser.role(),
                configService.currentOverrides(), userConfigService.overrides(RequestUser.uid()),
                WorkflowDslCodecs.parseJsonObject(run.getInputs()),
                configService.getInt("workflow.maxSteps", ConfigDefaults.WORKFLOW_MAX_STEPS),
                null, null,
                ConfigDefaults.WORKFLOW_TRACE_INPUT_MAX,
                ConfigDefaults.WORKFLOW_TRACE_OUTPUT_MAX,
                ConfigDefaults.WORKFLOW_TRACE_ERROR_MAX);
    }

    /**
     * 实时观测通道（有观众的运行才装）：节点完成推 trace、节点开始推 node_start（供并发可视化）。
     * 两个回调的异常都在 ctx 侧兜住，不影响执行。
     */
    void installStreamSinks(String runId, WorkflowRunCtx ctx) {
        ctx.setTraceSink(tr -> stream.publishTrace(runId, tr));
        ctx.setNodeStartSink(m -> stream.publishNodeStart(runId, m));
    }

    /**
     * 节点表单「留空」时的展示值（登录用户可读）：只剩检索节点低分门的内置默认。
     * <p>不复用 {@code GET /config}：那是管理端点，普通用户 403，于是画布上只有「留空跟随全局」六个字、
     * 不知道跟随的是多少——用户要么猜，要么随手填一个把它固化成节点覆盖。
     * 与 {@code WorkflowRunCtx} 实际取的是同一份。
     */
    WorkflowConfigDefaultsVo configDefaults() {
        // 检索分门已归知识库级参数（全局默认值层退役）：节点「留空跟随」的是内置默认常量
        return new WorkflowConfigDefaultsVo(ConfigDefaults.RETRIEVAL_MIN_CONTEXT_SCORE);
    }
}
