package com.wenqu.ai.service;

import com.wenqu.ai.config.ConfigDefaults;
import com.alibaba.cloud.ai.graph.CompiledGraph;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.ApiKeyMapper;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.mapper.WorkflowMapper;
import com.wenqu.ai.mapper.WorkflowRunMapper;
import com.wenqu.ai.mapper.WorkflowVersionMapper;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.model.WorkflowVersion;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.Notification;
import com.wenqu.ai.model.Project;
import com.wenqu.ai.model.ToolApproval;
import com.wenqu.ai.model.User;
import com.wenqu.ai.thread.ThreadPoolManager;
import com.wenqu.ai.util.BatchResults;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.util.SsrfGuard;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 工作流管理：DSL 是唯一真源，本服务做
 * 存储 + 校验 + 编译 dry-run 的编排，以及调试运行（run）与运行记录查询。
 * <p>
 * 归属口径：谁建归谁——仅<b>创建者本人</b>可见可管（{@link ResourceVisibilityService#canRead}），
 * 启用发布语义后 api/agent 触发同样要求「对触发者可见」。
 * <p>
 * 三种触发与各自跑的 DSL：
 * <ul>
 *   <li><b>manual</b>（画布调试／本服务 {@link #run}）：跑<b>草稿</b> DSL，支持人工审核挂起；</li>
 *   <li><b>api</b>（外部 Key 触发 {@link #runByApi}）：跑<b>已发布</b> DSL，遇审核节点 fail-loud；</li>
 *   <li><b>agent</b>（智能体绑定 {@link #runForAgent}）：跑<b>已发布</b> DSL，流式 token 透传，
 *       同样不支持审核节点。</li>
 * </ul>
 * <p>
 * 运行语义：每次运行把当时的 DSL <b>快照</b>进 {@code c_ai_workflow_run}（执行不可变，
 * 改画布不影响历史回放）；run 记录先落（status=running）再执行、finally 收口——
 * 崩在中途也留得住 trace。同步调试失败不抛 500，返回 status=failed 的 run 对象，
 * 前端直接展示 trace 定位问题节点。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkflowService {

    /** DSL 体积上限（含画布坐标；真实工作流几十 KB 封顶，512KB 已留足冗余） */
    private static final int MAX_DSL_CHARS = 512 * 1024;

    /**
     * run 级执行线程池（硬超时用）：把图调用从请求线程挪到独立线程，主线程带时限等待。
     * cached + daemon：并发量 = 同时在跑的工作流数，线程随用随建、空闲即回收。
     */
    private static final java.util.concurrent.ExecutorService RUN_POOL =
            java.util.concurrent.Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "wf-run");
                t.setDaemon(true);
                return t;
            });

    private final WorkflowMapper workflowMapper;
    private final WorkflowRunMapper runMapper;
    private final WorkflowVersionMapper versionMapper;
    private final ToolApprovalMapper toolApprovalMapper;
    private final UserMapper userMapper;
    private final ApiKeyMapper apiKeyMapper;
    private final AgentService agentService;
    private final WorkflowValidator validator;
    private final WorkflowEngine engine;
    private final ConfigService configService;
    private final UserConfigService userConfigService;
    private final ResourceVisibilityService visibility;
    /** 工作区归属校验（工作流可挂工作区，运行记录与运行期会话跟着走） */
    private final ProjectService projectService;
    private final WorkflowRunStreamService stream;
    private final NotificationService notificationService;
    private final UserRoleService userRoleService;

    /** 发布/版本历史（版本表写操作与回滚语义）：依赖本类注入的 mapper，故懒建 */
    private WorkflowVersionService versionService;
    /** 自动化配置（定时/回调/webhook/事件订阅） */
    private WorkflowAutomationService automationService;
    /** 终态回调出站（旁路，失败不影响收口） */
    private WorkflowCallbackNotifier callbackNotifier;

    private WorkflowVersionService versionService() {
        if (versionService == null) versionService = new WorkflowVersionService(versionMapper);
        return versionService;
    }

    private WorkflowAutomationService automationService() {
        if (automationService == null) automationService = new WorkflowAutomationService(workflowMapper);
        return automationService;
    }

    private WorkflowCallbackNotifier callbackNotifier() {
        if (callbackNotifier == null) callbackNotifier = new WorkflowCallbackNotifier(workflowMapper);
        return callbackNotifier;
    }

    /**
     * 异步运行派发池（run 异步化 + 排队可见）：core=max=workflow.maxConcurrentRuns，
     * 有界队列 workflow.runQueueCapacity——队列满即拒绝（fail-loud，不无限堆积）。
     * 与 run 级超时用的 {@link #RUN_POOL} 分开：异步任务若与超时包装同池，池满时会自我等待死锁。
     * 池与热调逻辑见 {@link WorkflowDispatchPool}。
     */

    /**
     * 运行主体（触发者身份）：触发者不一定是登录用户——外部 API Key 触发时身份是
     * <b>Key 的归属用户</b>（{@code c_ai_api_key.created_by}），故身份显式封装传递，
     * 不直接读 {@link RequestUser}（API Key 请求没有登录令牌，ThreadLocal 是 SYSTEM）。
     */
    public record Principal(String uid, String departmentId, String role) {
        public static Principal current() {
            return new Principal(RequestUser.uid(), RequestUser.departmentId(), RequestUser.role());
        }

        public static Principal ofUser(String uid, UserMapper userMapper, UserRoleService userRoleService) {
            String dept = null, role = "user";
            if (uid != null && !uid.isBlank()) {
                User u = userMapper.selectById(uid);
                if (u != null) {
                    dept = u.getDepartmentId();
                    role = userRoleService.primaryRole(uid);
                }
            }
            return new Principal(uid, dept, role);
        }
    }

    /** 可见的工作流列表（语义见 {@link WorkflowQueryService#listVisible}）。 */
    public Map<String, Object> listVisible() {
        return queryService().listVisible(queryHost, Principal.current());
    }

    /** 详情（共享只读者也能加载画布）：附 myPermission/mine，回调密钥本体不外泄 */
    public Workflow getVisible(String id) {
        return queryService().getVisible(queryHost, id);
    }

    /** 取一条工作流并要求管理权（创建者）；不存在与无权都按 404（不泄露存在性） */
    public Workflow requireManage(String id) {
        return queryService().requireManage(queryHost, id);
    }

    /** 取一条工作流并要求读取权（创建者 / 共享读取 / 共享管理）；不存在与无权都按 404 */
    public Workflow requireRead(String id) {
        return queryService().requireRead(queryHost, id);
    }

    /** 归属本人可管的工作流（不存在 / 无管理权返回 null）——市场上架附带绑定工作流用，不 fail-loud */
    public Workflow getOwnOrNull(String id) {
        return queryService().getOwnOrNull(queryHost, id);
    }

    private static ResourceVisibilityService.Principal vp(Principal p) {
        return new ResourceVisibilityService.Principal(p.uid(), p.departmentId(), p.role());
    }

    private WorkflowQueryService queryService;

    private WorkflowQueryService queryService() {
        if (queryService == null) queryService = new WorkflowQueryService();
        return queryService;
    }

    private final WorkflowQueryService.Host queryHost = new WorkflowQueryService.Host() {
        @Override
        public WorkflowMapper workflowMapper() {
            return workflowMapper;
        }

        @Override
        public WorkflowRunMapper runMapper() {
            return runMapper;
        }

        @Override
        public ResourceVisibilityService visibility() {
            return visibility;
        }

        @Override
        public ResourceVisibilityService.Principal principal(Principal p) {
            return vp(p);
        }
    };

    /** 新建（校验/归属口径见 {@link WorkflowCatalogService#create}）。 */
    public Workflow create(String name, String description, String dslText) {
        return create(name, description, dslText, null);
    }

    /** 带工作区归属的创建（projectId 为空=不挂工作区；非空必须属于本人，fail-loud） */
    public Workflow create(String name, String description, String dslText, String projectId) {
        return catalogService().create(catalogHost, name, description, dslText, projectId);
    }

    /** 更新：只改传了的字段；dsl 有变更时重新校验 */
    public Workflow update(String id, String name, String description, String dslText) {
        return update(id, name, description, dslText, null);
    }

    /** 带工作区归属的更新（projectId 非 null 才改；空串=解除关联） */
    public Workflow update(String id, String name, String description, String dslText, String projectId) {
        return catalogService().update(catalogHost, id, name, description, dslText, projectId);
    }

    /** 删除（本人的）：连带运行记录保留（审计与回放价值独立于定义存在） */
    public void delete(String id) {
        catalogService().delete(catalogHost, id);
    }

    /** 批量删除（仅本人创建的可删）：返回 {succeeded:[id], failed:[{id,name,error}]} */
    public Map<String, Object> batchDelete(List<String> ids) {
        return catalogService().batchDelete(catalogHost, ids);
    }

    /** 批量发布：逐条复用单条发布语义；校验不过的条目进 failed 带原因 */
    public Map<String, Object> batchPublish(List<String> ids, String note) {
        return catalogService().batchPublish(catalogHost, ids, note);
    }

    /** 批量下线：逐条已发布 → 草稿；非已发布条目进 failed 带原因（不静默跳过） */
    public Map<String, Object> batchUnpublish(List<String> ids) {
        return catalogService().batchUnpublish(catalogHost, ids);
    }

    /** 校验 + 编译 dry-run（保存前/画布实时校验共用，语义见 {@link WorkflowCatalogService#validate}）。 */
    public Map<String, Object> validate(String dslText) {
        return catalogService().validate(catalogHost, dslText);
    }

    private WorkflowCatalogService catalogService;

    private WorkflowCatalogService catalogService() {
        if (catalogService == null) catalogService = new WorkflowCatalogService(projectService);
        return catalogService;
    }

    private final WorkflowCatalogService.Host catalogHost = new WorkflowCatalogService.Host() {
        @Override
        public WorkflowMapper workflowMapper() {
            return workflowMapper;
        }

        @Override
        public WorkflowValidator validator() {
            return validator;
        }

        @Override
        public Workflow requireManage(String id) {
            return WorkflowService.this.requireManage(id);
        }

        @Override
        public WorkflowDsl parseDsl(String dslText) {
            return WorkflowService.this.parseDsl(dslText);
        }

        @Override
        public void assertCompilable(WorkflowDsl dsl) {
            WorkflowService.this.assertCompilable(dsl);
        }

        @Override
        public String resolveProjectId(String projectId) {
            return WorkflowService.this.resolveProjectId(projectId);
        }

        @Override
        public void publish(String id, String note) {
            WorkflowService.this.publish(id, note);
        }

        @Override
        public void unpublish(String id) {
            WorkflowService.this.unpublish(id);
        }
    };

    /** DSL 解析（JSON 语法错误包装成用户可读提示，fastjson2 的 offset 信息保留） */
    private WorkflowDsl parseDsl(String dslText) {
        if (dslText == null || dslText.isBlank()) throw new BizException("工作流定义不能为空");
        if (dslText.length() > MAX_DSL_CHARS) throw new BizException("工作流定义超过体积上限（512KB）");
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
    private void assertCompilable(WorkflowDsl dsl) {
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

    // --------------------------------------------------------------------------------------------------
    // 模板库 / 委派编排转工作流
    // --------------------------------------------------------------------------------------------------

    /** 内置模板清单（见 {@link WorkflowTemplates}）：dsl 字段画布/创建接口直接可用 */
    public List<Map<String, Object>> templates() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (WorkflowTemplates.Template t : WorkflowTemplates.list()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", t.key());
            m.put("name", t.name());
            m.put("description", t.description());
            m.put("nodeCount", t.nodeCount());
            m.put("dsl", t.dsl());
            out.add(m);
        }
        return out;
    }

    /** 把智能体的委派编排一键转成工作流（语义与可见性口径见 {@link WorkflowAgentBlueprint}）。 */
    public Workflow createFromAgent(String agentId) {
        return blueprint.fromAgent(blueprintHost, agentId,
                (name, description, dslText) -> create(name, description, dslText));
    }

    private final WorkflowAgentBlueprint blueprint = new WorkflowAgentBlueprint();

    private final WorkflowAgentBlueprint.Host blueprintHost = new WorkflowAgentBlueprint.Host() {
        @Override
        public Agent resolveAgent(String agentId) {
            return agentService.resolveForTurn(agentId, null);
        }
    };

    // --------------------------------------------------------------------------------------------------
    // 发布与版本（草稿可改，已发布行为冻结；回滚 = 以历史版本 DSL 再发一版）
    // --------------------------------------------------------------------------------------------------

    /** 发布当前草稿为新版本（语义与校验顺序见 {@link WorkflowVersionService#publish}）。 */
    public Map<String, Object> publish(String id, String note) {
        return versionService().publish(versionHost, id, note);
    }

    /** 下线（回到草稿态）：已发布版本记录保留。 */
    public Map<String, Object> unpublish(String id) {
        return versionService().unpublish(versionHost, id);
    }

    /** 版本历史（新→旧；共享只读者可见）。 */
    public List<Map<String, Object>> listVersions(String id) {
        return versionService().listVersions(versionHost, id);
    }

    /** 回滚 = 以历史版本 DSL 再发一版（不改写历史）。 */
    public Map<String, Object> rollback(String id, int targetVersion) {
        return versionService().rollback(versionHost, id, targetVersion);
    }

    /** 版本服务出口：取行/校验/编译都复用本类的既有实现，不复制依赖。 */
    private final WorkflowVersionService.Host versionHost = new WorkflowVersionService.Host() {
        @Override
        public WorkflowMapper workflowMapper() {
            return workflowMapper;
        }

        @Override
        public WorkflowValidator validator() {
            return validator;
        }

        @Override
        public Workflow requireManage(String id) {
            return WorkflowService.this.requireManage(id);
        }

        @Override
        public Workflow requireRead(String id) {
            return WorkflowService.this.requireRead(id);
        }

        @Override
        public WorkflowDsl parseDsl(String dslText) {
            return WorkflowService.this.parseDsl(dslText);
        }

        @Override
        public void assertCompilable(WorkflowDsl dsl) {
            WorkflowService.this.assertCompilable(dsl);
        }
    };

    // --------------------------------------------------------------------------------------------------
    // API 触发 / 智能体绑定（跑已发布版本）
    // --------------------------------------------------------------------------------------------------

    /** 外部 API Key 触发（语义见 {@link WorkflowRunEntryService#runByApi}）。 */
    public WorkflowRun runByApi(String workflowId, Map<String, Object> inputs, String apiKeyId) {
        return runEntryService().runByApi(runEntryHost, workflowId, inputs, apiKeyId);
    }

    /** 外部调用方查运行记录：可见性口径与触发一致（不可见一律 404） */
    public WorkflowRun getRunForApi(String workflowId, String runId, String apiKeyId) {
        return runEntryService().getRunForApi(runEntryHost, workflowId, runId, apiKeyId);
    }

    /** 智能体绑定的对话型运行（跑已发布版本，token 流式透传）。 */
    public WorkflowRun runForAgent(String workflowId, Map<String, Object> inputs, Principal p,
                                     Consumer<String> tokenSink) {
        return runForAgent(workflowId, inputs, p, tokenSink, null);
    }

    /** 智能体对话触发（带图片通道）：retrieval 节点完成图片编号后回调有序 URL 列表。 */
    public WorkflowRun runForAgent(String workflowId, Map<String, Object> inputs, Principal p,
                                     Consumer<String> tokenSink, Consumer<List<String>> imageSink) {
        return runForAgent(workflowId, inputs, p, tokenSink, imageSink, 0);
    }

    /** 智能体对话触发（带嵌套深度，防环上限见 {@link WorkflowRunEntryService#runForAgent}）。 */
    public WorkflowRun runForAgent(String workflowId, Map<String, Object> inputs, Principal p,
                                     Consumer<String> tokenSink, Consumer<List<String>> imageSink, int wfDepth) {
        return runEntryService().runForAgent(runEntryHost, workflowId, inputs, p, tokenSink, imageSink, wfDepth);
    }

    /** 人工审核节点在无审批交互面的触发方式下 fail-loud（不静默自动放行）。 */
    private static void assertNoApprovalNode(WorkflowDsl dsl, String triggerName) {
        WorkflowRunEntryService.assertNoApprovalNode(dsl, triggerName);
    }

    /** 同步调试运行：失败不抛（返回 status=failed 的 run，error 带原因）。 */
    public WorkflowRun run(String id, Map<String, Object> inputs) {
        return runEntryService().run(runEntryHost, id, inputs);
    }

    /** 异步调试运行：创建即返回 queued，执行在派发池里跑。 */
    public WorkflowRun runAsync(String id, Map<String, Object> inputs) {
        return runEntryService().runAsync(runEntryHost, id, inputs);
    }

    private WorkflowRunEntryService runEntryService;

    private WorkflowRunEntryService runEntryService() {
        if (runEntryService == null) runEntryService = new WorkflowRunEntryService();
        return runEntryService;
    }

    private final WorkflowRunEntryService.Host runEntryHost = new WorkflowRunEntryService.Host() {
        @Override
        public WorkflowMapper workflowMapper() {
            return workflowMapper;
        }

        @Override
        public WorkflowRunMapper runMapper() {
            return runMapper;
        }

        @Override
        public ApiKeyMapper apiKeyMapper() {
            return apiKeyMapper;
        }

        @Override
        public UserMapper userMapper() {
            return userMapper;
        }

        @Override
        public UserRoleService userRoleService() {
            return userRoleService;
        }

        @Override
        public ResourceVisibilityService visibility() {
            return visibility;
        }

        @Override
        public WorkflowDsl parseDsl(String dslText) {
            return WorkflowService.this.parseDsl(dslText);
        }

        @Override
        public void assertProjectActive(Workflow row) {
            WorkflowService.this.assertProjectActive(row);
        }

        @Override
        public WorkflowRun newRun(Workflow row, String dslText, String triggerType, String triggeredBy,
                                  String apiKeyId, Integer version, String dslSource, Map<String, Object> inputs) {
            return WorkflowService.this.newRun(row, dslText, triggerType, triggeredBy, apiKeyId, version,
                    dslSource, inputs);
        }

        @Override
        public WorkflowRunCtx newCtx(String runId, Principal p, Map<String, Object> inputs,
                                     Consumer<String> tokenSink, Consumer<List<String>> imageSink) {
            return WorkflowService.this.newCtx(runId, p, inputs, tokenSink, imageSink);
        }

        @Override
        public void installStreamSinks(String runId, WorkflowRunCtx ctx) {
            WorkflowService.this.installStreamSinks(runId, ctx);
        }

        @Override
        public void beginStream(String runId, String uid) {
            stream.beginRun(runId, uid);
        }

        @Override
        public void submitAsync(WorkflowRun run, WorkflowRunCtx ctx, Workflow row, WorkflowDsl dsl) {
            WorkflowService.this.submitAsync(run, ctx, row, dsl);
        }

        @Override
        public void publishDone(String runId, WorkflowRun run) {
            stream.publishDone(runId, run);
        }

        @Override
        public WorkflowRun execute(Workflow row, String dslText, String triggerType, String triggeredBy,
                                   String apiKeyId, Integer version, String dslSource,
                                   Map<String, Object> inputs, Consumer<String> tokenSink,
                                   Consumer<List<String>> imageSink, Principal p, int wfDepth) {
            return WorkflowService.this.execute(row, dslText, triggerType, triggeredBy, apiKeyId, version,
                    dslSource, inputs, tokenSink, imageSink, p, wfDepth);
        }
    };

    private final WorkflowDispatchPool dispatchPoolHolder = new WorkflowDispatchPool();

    /** 派发池出口：并发上限与队列容量都在运行时现读。 */
    private final WorkflowDispatchPool.Host dispatchHost = new WorkflowDispatchPool.Host() {
        @Override
        public int maxConcurrentRuns() {
            return configService.getInt("workflow.maxConcurrentRuns", 4);
        }

        @Override
        public int runQueueCapacity() {
            return configService.getInt("workflow.runQueueCapacity", ConfigDefaults.WORKFLOW_RUN_QUEUE_CAPACITY);
        }

        @Override
        public void onConcurrencyChanged(int want, int have) {
            // 日志已在池侧打；这里留钩子便于后续扩（如重算排队指标）
        }
    };

    private java.util.concurrent.ThreadPoolExecutor dispatchPool() {
        return dispatchPoolHolder.pool(dispatchHost);
    }

    /**
     * 并发上限是运行时旋钮：改 {@code workflow.maxConcurrentRuns} 后直接调池，不必重启。
     */
    @jakarta.annotation.PostConstruct
    void registerDispatchHotReload() {
        configService.addChangeListener(changed -> {
            if (changed == null || !changed.contains("workflow.maxConcurrentRuns")) return;
            dispatchPoolHolder.applyConcurrency(dispatchHost,
                    Math.max(1, configService.getInt("workflow.maxConcurrentRuns", 4)));
        });
    }

    /**
     * 投递异步运行。任务启动时用<b>条件更新 queued→running</b> 占位：被取消（状态已非 queued）则直接退出——
     * 与 {@link #cancelQueuedRun} 的 queued→failed 条件更新互斥，天然无竞态（不靠 Future.cancel 的时序）。
     * 队列满则拒绝并落 failed（fail-loud，不静默排队到天荒地老）。
     */
    private void submitAsync(WorkflowRun run, WorkflowRunCtx ctx, Workflow row, WorkflowDsl dsl) {
        try {
            dispatchPool().execute(() -> {
                int started = runMapper.update(null, new LambdaUpdateWrapper<WorkflowRun>()
                        .eq(WorkflowRun::getId, run.getId())
                        .eq(WorkflowRun::getStatus, "queued")
                        .set(WorkflowRun::getStatus, "running"));
                if (started == 0) return;   // 已被取消：状态不再是 queued
                run.setStatus("running");
                stream.publishStatus(run.getId(), "running", null);
                runGraph(run, ctx, row, dsl);
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            run.setStatus("failed");
            run.setError("运行队列已满（workflow.runQueueCapacity=" + configService.getInt("workflow.runQueueCapacity", ConfigDefaults.WORKFLOW_RUN_QUEUE_CAPACITY)
                    + "），请稍后重试");
            run.setFinishedAt(LocalDateTime.now());
            run.setDurationMs(0L);
            runMapper.updateById(run);
            stream.publishDone(run.getId(), run);
            throw new BizException("运行队列已满，请稍后重试");
        }
    }

    /** 取消排队中的运行（语义见 {@link WorkflowRunEntryService#cancelQueued}）。 */
    public WorkflowRun cancelQueuedRun(String workflowId, String runId) {
        return runEntryService().cancelQueued(runEntryHost, workflowId, runId);
    }

    /**
     * 同步执行内核（调试运行 / API / 智能体 / 定时共用）：建 ctx + run 记录 → 图执行 → 收口。
     * 失败不抛（返回 status=failed 的 run，error 带原因）——调试入口要让用户拿到 trace。
     * <b>人工审核挂起</b>：审核节点落 PENDING 审批记录后抛 WorkflowSuspendException，
     * run 落 waiting_approval + 状态快照（已完成节点全量输出），审批接口按快照恢复续跑。
     *
     * @param dslText    本次运行锁定的 DSL（草稿或已发布版本）
     * @param tokenSink  非空时 llm 节点改走流式并把文本块即时交给它（对话型接入）
     */
    private WorkflowRun execute(Workflow row, String dslText, String triggerType, String triggeredBy,
                                  String apiKeyId, Integer version, String dslSource,
                                  Map<String, Object> inputs, Consumer<String> tokenSink,
                                  Consumer<List<String>> imageSink, Principal p) {
        return execute(row, dslText, triggerType, triggeredBy, apiKeyId, version, dslSource,
                inputs, tokenSink, imageSink, p, 0);
    }

    /** 全量重载：wfDepth 为本次运行所处的嵌套层（0=顶层；防环链深随 ctx 贯穿到子智能体节点，见 runForAgent） */
    private WorkflowRun execute(Workflow row, String dslText, String triggerType, String triggeredBy,
                                  String apiKeyId, Integer version, String dslSource,
                                  Map<String, Object> inputs, Consumer<String> tokenSink,
                                  Consumer<List<String>> imageSink, Principal p, int wfDepth) {
        WorkflowDsl dsl = parseDsl(dslText);
        WorkflowRun run = newRun(row, dslText, triggerType, triggeredBy, apiKeyId, version, dslSource, inputs);
        WorkflowRunCtx ctx = newCtx(run.getId(), p, inputs, tokenSink, imageSink, wfDepth);
        runMapper.insert(run);
        return runGraph(run, ctx, row, dsl);
    }

    /** 建运行记录（未落库；status 由调用方按同步/异步设定） */
    private WorkflowRun newRun(Workflow row, String dslText, String triggerType, String triggeredBy,
                               String apiKeyId, Integer version, String dslSource, Map<String, Object> inputs) {
        WorkflowRun run = new WorkflowRun();
        run.setId(UUID.randomUUID().toString());
        run.setWorkflowId(row.getId());
        run.setProjectId(row.getProjectId());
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

    /**
     * 实时观测通道（有观众的运行才装）：节点完成推 trace、节点开始推 node_start（供并发可视化）。
     * 两个回调的异常都在 ctx 侧兜住，不影响执行。
     */
    private void installStreamSinks(String runId, WorkflowRunCtx ctx) {
        ctx.setTraceSink(tr -> stream.publishTrace(runId, tr));
        ctx.setNodeStartSink(m -> stream.publishNodeStart(runId, m));
    }

    /** 建运行上下文（trace 增量回调由调用方按需安装，见 {@code ctx.setTraceSink}） */
    private WorkflowRunCtx newCtx(String runId, Principal p, Map<String, Object> inputs,
                                  Consumer<String> tokenSink, Consumer<List<String>> imageSink) {
        return newCtx(runId, p, inputs, tokenSink, imageSink, 0);
    }

    /** 全量重载：wfDepth 随 ctx 贯穿（子智能体节点的问答轮据此继续计数防环，见 runForAgent） */
    private WorkflowRunCtx newCtx(String runId, Principal p, Map<String, Object> inputs,
                                  Consumer<String> tokenSink, Consumer<List<String>> imageSink, int wfDepth) {
        return new WorkflowRunCtx(runId, p.uid(), p.departmentId(), p.role(),
                configService.currentOverrides(), userConfigService.overrides(p.uid()), inputs,
                configService.getDouble("chat.temperature"),
                configService.getInt("workflow.maxSteps", ConfigDefaults.WORKFLOW_MAX_STEPS),
                tokenSink, imageSink,
                ConfigDefaults.WORKFLOW_TRACE_INPUT_MAX,
                ConfigDefaults.WORKFLOW_TRACE_OUTPUT_MAX,
                ConfigDefaults.WORKFLOW_TRACE_ERROR_MAX,
                wfDepth);
    }

    /**
     * 节点表单「留空跟随全局」背后的当前全局值（登录用户可读）。
     * <p>不复用 {@code GET /config}：那是管理端点，普通用户 403，于是画布上只有「留空跟随全局」六个字、
     * 不知道跟随的是多少——用户要么猜，要么随手填一个把它固化成节点覆盖。
     * 只回这两个数值键（LLM 节点温度兜底、检索节点低分门），与 {@code WorkflowRunCtx} 实际取的是同一份。
     */
    public Map<String, Object> configDefaults() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("chat.temperature", configService.get("chat.temperature"));
        // 检索分门已归知识库级参数（全局默认值层退役）：节点「留空跟随」的是内置默认常量
        out.put("retrieval.minContextScore", ConfigDefaults.RETRIEVAL_MIN_CONTEXT_SCORE);
        return out;
    }

    /** 图执行内核（同步/异步共用）：入参校验 → 模型预解析（fail-fast）→ 编译 → 执行 → 出参提取 → 收口 */
    /** 工作区归属校验：空 -> null（不挂工作区）；非空必须是本人的工作区（fail-loud）。 */
    private String resolveProjectId(String projectId) {
        if (projectId == null) return null;
        String pid = projectId.trim();
        if (pid.isEmpty()) return null;
        Project p = projectService.ownedOrNull(RequestUser.uid(), pid);
        if (p == null) {
            throw new BizException("工作区不存在或不属于你：" + pid);
        }
        // 归档=收工：不给已归档的工作区挂新工作流（恢复后再绑）
        if (Project.STATUS_ARCHIVED.equals(p.getStatus())) {
            throw new BizException("工作区已归档：恢复后才能把工作流挂到它上面");
        }
        return pid;
    }

    /**
     * 归档=收工：归属的工作区已归档则不许运行（fail-loud）。
     * <p>手动/调试触发直接抛错让人知道为什么没跑；定时触发由调用方按「跳过本轮」处理
     * （背景扫描没有人看报错，留一条跳过记录即可）。
     */
    private void assertProjectActive(Workflow row) {
        if (row == null || row.getProjectId() == null || row.getProjectId().isBlank()) return;
        Project p = projectService.byId(row.getProjectId());
        if (p != null && Project.STATUS_ARCHIVED.equals(p.getStatus())) {
            String name = p.getName() == null || p.getName().isBlank() ? "未命名工作区" : p.getName();
            throw new BizException("工作区「" + name + "」已归档：恢复后才能运行");
        }
    }

    private WorkflowRun runGraph(WorkflowRun run, WorkflowRunCtx ctx, Workflow row, WorkflowDsl dsl) {
        try {
            // 工作区归属：工作流挂工作区时，运行期创建的临时会话要带上同一个工作区 ——
            // 这样运行中产生的产物（presentArtifact / deliver_artifact）才会落进工作区
            ctx.projectId = row == null ? null : row.getProjectId();
            WorkflowEngine.checkStartInputs(dsl, ctx.inputs);
            engine.resolveModels(dsl, ctx);
            CompiledGraph compiled = engine.compile(dsl, ctx);
            Optional<com.alibaba.cloud.ai.graph.OverAllState> result = invokeGraph(compiled);
            if (result.isEmpty()) {
                throw new BizException("图执行未返回终态（可能被步数上限截断，workflow.maxSteps=" + ctx.maxSteps + "）");
            }
            Map<String, Object> outputs = engine.extractOutputs(dsl, result.get());
            run.setStatus("success");
            run.setOutputs(JSON.toJSONString(outputs));
            log.info("[WORKFLOW] 运行成功：{}（{}）run={} 耗时 {}ms", row.getName(), row.getId(), run.getId(),
                    System.currentTimeMillis() - ctx.t0);
            return finish(run, ctx, null);
        } catch (RunTimeoutException e) {
            // run 硬超时——落 timeout 终态（error 带原因与调参指引），执行线程已中断回收
            log.warn("[WORKFLOW] 运行超时：{}（{}）run={}：{} 秒", row.getName(), row.getId(), run.getId(), e.seconds);
            run.setStatus("timeout");
            writeCheckpoint(run, ctx);   // 中断前已完成的节点进检查点，支持从失败点续跑
            return finish(run, ctx, "运行超时（" + e.seconds + " 秒未跑完，workflow.runTimeoutSeconds，0=不限制）");
        } catch (BizException e) {
            log.warn("[WORKFLOW] 运行失败：{}（{}）run={}：{}", row.getName(), row.getId(), run.getId(), e.getMessage());
            writeCheckpoint(run, ctx);   // 检查点：已完成的节点输出进快照（空则不写，无检查点可言）
            return finish(run, ctx, e.getMessage());
        } catch (Exception e) {
            WorkflowSuspendException suspend = findSuspend(e);
            if (suspend != null) {
                // 挂起收口：waiting_approval + 状态快照（已完成节点全量输出），等审批接口恢复
                run.setStatus("waiting_approval");
                Map<String, Object> snapshot = new LinkedHashMap<>();
                snapshot.put("outputs", ctx.fullOutputs);
                snapshot.put("pendingNode", suspend.nodeId);
                run.setStateSnapshot(JSON.toJSONString(snapshot));
                log.info("[WORKFLOW] 运行挂起待审核：{}（{}）run={} 节点={} approval={}",
                        row.getName(), row.getId(), run.getId(), suspend.nodeId, suspend.approvalId);
                return finish(run, ctx, null);
            }
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            log.warn("[WORKFLOW] 运行异常：{}（{}）run={}：{}", row.getName(), row.getId(), run.getId(), cause.toString());
            writeCheckpoint(run, ctx);   // 检查点：同上（引擎层失败重试耗尽后的终态收口）
            return finish(run, ctx, cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage());
        }
    }

    /**
     * 失败检查点：failed/timeout 收口前，把<b>已成功节点的全量输出</b>写进 run.state_snapshot
     * （挂起-快照-短路重放范式的失败场景复用）。快照为空（第一个节点都没跑成）时不写——
     * 没有可恢复的内容，续跑等价于重跑，前端不展示「续跑」入口。
     */
    private static void writeCheckpoint(WorkflowRun run, WorkflowRunCtx ctx) {
        if (ctx.fullOutputs.isEmpty()) return;
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("outputs", ctx.fullOutputs);
        run.setStateSnapshot(JSON.toJSONString(snapshot));
    }

    /** run 级超时信号（内部用）：带超时秒数，收口处转 timeout 终态 */
    private static final class RunTimeoutException extends RuntimeException {
        final int seconds;
        RunTimeoutException(int seconds) { super("run timeout: " + seconds + "s"); this.seconds = seconds; }
    }

    /**
     * 执行图（run 硬超时）：{@code workflow.runTimeoutSeconds} &gt; 0 时把图调用丢进独立线程池、
     * 主线程带时限等待——超时 cancel(true) 中断执行线程并抛 {@link RunTimeoutException}。
     * 图内部跑在框架的 reactor 调度上，中断能解开"主线程阻塞等待"这一层；真正的长任务
     * （LLM/HTTP/子智能体）各有节点级超时兜底，不会无限占用公共池。
     * 0 = 不限制（直接同步调用，不多付一次线程切换）。
     */
    private Optional<com.alibaba.cloud.ai.graph.OverAllState> invokeGraph(CompiledGraph compiled) throws Exception {
        int timeoutSeconds = configService.getInt("workflow.runTimeoutSeconds", 0);
        if (timeoutSeconds <= 0) {
            return compiled.invoke(Map.of());
        }
        java.util.concurrent.Future<Optional<com.alibaba.cloud.ai.graph.OverAllState>> future =
                RUN_POOL.submit(() -> compiled.invoke(Map.of()));
        try {
            return future.get(timeoutSeconds, java.util.concurrent.TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException te) {
            future.cancel(true);
            throw new RunTimeoutException(timeoutSeconds);
        } catch (java.util.concurrent.ExecutionException ee) {
            Throwable c = ee.getCause() != null ? ee.getCause() : ee;
            throw c instanceof Exception ex ? ex : ee;
        }
    }

    /** 异常链里找挂起信号（框架会把节点异常包进 ExecutionException/CompletionException） */
    private static WorkflowSuspendException findSuspend(Throwable t) {
        while (t != null) {
            if (t instanceof WorkflowSuspendException s) return s;
            t = t.getCause();
        }
        return null;
    }

    /** 审批裁决并恢复续跑（挂起-快照-短路重放，语义见 {@link WorkflowRecoveryService#approve}）。 */
    public WorkflowRun approveRun(String workflowId, String runId, boolean approved) {
        return recoveryService().approve(recoveryHost, workflowId, runId, approved);
    }

    /** 失败检查点续跑（语义见 {@link WorkflowRecoveryService#resume}）。 */
    public WorkflowRun resumeRun(String workflowId, String runId) {
        return recoveryService().resume(recoveryHost, workflowId, runId);
    }

    /** 某次运行的待审批信息（前端审批卡）；无则返回 null。 */
    public ToolApproval pendingApproval(String workflowId, String runId) {
        return recoveryService().pendingApproval(recoveryHost, workflowId, runId);
    }

    private WorkflowRecoveryService recoveryService;

    private WorkflowRecoveryService recoveryService() {
        if (recoveryService == null) recoveryService = new WorkflowRecoveryService();
        return recoveryService;
    }

    /** 恢复侧出口：图执行/收口/检查点都复用本类既有实现。 */
    private final WorkflowRecoveryService.Host recoveryHost = new WorkflowRecoveryService.Host() {
        @Override
        public WorkflowRun getRun(String workflowId, String runId) {
            return WorkflowService.this.getRun(workflowId, runId);
        }

        @Override
        public ToolApprovalMapper toolApprovalMapper() {
            return toolApprovalMapper;
        }

        @Override
        public WorkflowDsl parseDsl(String dslText) {
            return WorkflowService.this.parseDsl(dslText);
        }

        @Override
        public WorkflowRunCtx newResumeCtx(WorkflowRun run) {
            return new WorkflowRunCtx(run.getId(), RequestUser.uid(), RequestUser.departmentId(), RequestUser.role(),
                    configService.currentOverrides(), userConfigService.overrides(RequestUser.uid()),
                    WorkflowDslCodecs.parseJsonObject(run.getInputs()),
                    configService.getDouble("chat.temperature"),
                    configService.getInt("workflow.maxSteps", ConfigDefaults.WORKFLOW_MAX_STEPS),
                    null, null,
                    ConfigDefaults.WORKFLOW_TRACE_INPUT_MAX,
                    ConfigDefaults.WORKFLOW_TRACE_OUTPUT_MAX,
                    ConfigDefaults.WORKFLOW_TRACE_ERROR_MAX);
        }

        @Override
        public void attachStream(String runId, WorkflowRunCtx ctx) {
            stream.beginRun(runId, RequestUser.uid());
            installStreamSinks(runId, ctx);
        }

        @Override
        public WorkflowEngine engine() {
            return engine;
        }

        @Override
        public Optional<com.alibaba.cloud.ai.graph.OverAllState> invokeGraph(
                CompiledGraph compiled) throws Exception {
            return WorkflowService.this.invokeGraph(compiled);
        }

        @Override
        public void writeCheckpoint(WorkflowRun run, WorkflowRunCtx ctx) {
            WorkflowService.writeCheckpoint(run, ctx);
        }

        @Override
        public WorkflowRun finish(WorkflowRun run, WorkflowRunCtx ctx, String error) {
            return WorkflowService.this.finish(run, ctx, error);
        }

        @Override
        public WorkflowSuspendException findSuspend(Throwable t) {
            return WorkflowService.findSuspend(t);
        }

        @Override
        public int timeoutSecondsOf(RuntimeException e) {
            return e instanceof RunTimeoutException rt ? rt.seconds : 0;
        }

        @Override
        public boolean isTimeout(RuntimeException e) {
            return e instanceof RunTimeoutException;
        }
    };

    /** 审批超时回收（ScheduleCenter 周期调用，语义见 {@link WorkflowApprovalReaper#reapTimeouts}）。 */
    public int reapApprovalTimeouts() {
        return reaper().reapTimeouts();
    }

    /** 运行记录超期物理清理（挂起审批的 run 不删）。 */
    public int cleanupExpiredRuns(int retentionDays) {
        return reaper().cleanupExpired(retentionDays);
    }

    private WorkflowApprovalReaper reaper;

    private WorkflowApprovalReaper reaper() {
        if (reaper == null) reaper = new WorkflowApprovalReaper(runMapper, toolApprovalMapper);
        return reaper;
    }

    /** 收口：写终态 + trace + 耗时（error 非空时仅在 run 还在 running 才置 failed——timeout 等终态由调用方先行设定） */
    private WorkflowRun finish(WorkflowRun run, WorkflowRunCtx ctx, String error) {
        if (error != null && "running".equals(run.getStatus())) run.setStatus("failed");
        run.setError(error == null ? null : WorkflowRunCtx.abbreviate(error, 1000));
        run.setNodeTraces(JSON.toJSONString(ctx.tracesSnapshot()));
        run.setFinishedAt(LocalDateTime.now());
        run.setDurationMs(System.currentTimeMillis() - ctx.t0);
        runMapper.updateById(run);
        callbackNotifier().fire(run);   // 终态回调（配置了才发；异步、失败不影响收口）
        notifyRunOutcome(run);           // 站内通知（旁路，失败不影响收口）
        // 进度流收口：终态关流；挂起（非终态）只推状态、保持流打开（等审批/超时回收再关）
        if (WorkflowRunStreamService.isTerminal(run.getStatus())) {
            stream.publishDone(run.getId(), run);
        } else {
            stream.publishStatus(run.getId(), run.getStatus(), null);
        }
        return run;
    }

    /**
     * 运行终态/挂起的站内通知（通知是旁路，内部已全捕获，失败不影响收口）：
     * <ul>
     *   <li><b>挂起待审核</b>：一律通知发起人——挂起意味着"等人裁决"，人在画布前也可能中途离开；</li>
     *   <li><b>失败/超时</b>：非 manual 触发才通知——manual 的发起人正在画布前看 SSE 实时进度，
     *       通知是噪音；schedule/api/agent 触发的发起人此时不在现场，必须可感知。</li>
     * </ul>
     */
    private void notifyRunOutcome(WorkflowRun run) {
        String status = run.getStatus();
        if ("waiting_approval".equals(status)) {
            notificationService.create(run.getTriggeredBy(), Notification.TYPE_WORKFLOW_APPROVAL,
                    "工作流「" + workflowName(run.getWorkflowId()) + "」运行挂起待审核",
                    "运行已在人工审核节点暂停，前往工作流画布查看并裁决。",
                    "workflow", run.getWorkflowId(), "approve:" + run.getId(), run.getId());
        } else if (("failed".equals(status) || "timeout".equals(status))
                && !"manual".equals(run.getTriggerType())) {
            String type = "timeout".equals(status) ? Notification.TYPE_WORKFLOW_TIMEOUT : Notification.TYPE_WORKFLOW_FAILED;
            notificationService.create(run.getTriggeredBy(), type,
                    "工作流「" + workflowName(run.getWorkflowId()) + "」运行" + ("timeout".equals(status) ? "超时" : "失败"),
                    (run.getError() == null || run.getError().isBlank()) ? null : run.getError(),
                    "workflow", run.getWorkflowId(), "wf:" + run.getWorkflowId(), null);
        }
    }

    /** 工作流名（通知文案用；行已删/不存在时回落 ID，不让通知发不出去） */
    private String workflowName(String workflowId) {
        Workflow w = workflowMapper.selectById(workflowId);
        return w == null ? workflowId : w.getName();
    }

    /** 某工作流的运行记录（最近 50 条，新→旧）：读取权校验后按 started_at 倒序（共享只读者可见） */
    public List<WorkflowRun> listRuns(String workflowId) {
        requireRead(workflowId);
        return runMapper.selectList(new LambdaQueryWrapper<WorkflowRun>()
                .eq(WorkflowRun::getWorkflowId, workflowId)
                .orderByDesc(WorkflowRun::getStartedAt)
                .last("LIMIT 50"));
    }

    /** 单条运行记录（含完整 trace）：读取权校验 + run 归属该工作流（共享只读者可见） */
    public WorkflowRun getRun(String workflowId, String runId) {
        requireRead(workflowId);
        WorkflowRun r = runMapper.selectById(runId);
        if (r == null || !workflowId.equals(r.getWorkflowId())) {
            throw new BizException(404, "运行记录不存在");
        }
        return r;
    }

    /**
     * 订阅某次运行的进度流：读取权校验后，按 run 快照（当前状态 + 已产生 trace）订阅——
     * 订阅前完成的节点由快照回放补齐，已终态则回放后立即关闭（断线重连 / 迟到订阅都不丢时间线）。
     */
    public org.springframework.web.servlet.mvc.method.annotation.SseEmitter subscribeRunStream(String workflowId, String runId) {
        WorkflowRun run = getRun(workflowId, runId);
        return stream.subscribe(runId, run.getStatus(), WorkflowDslCodecs.parseTraceList(run.getNodeTraces()));
    }

    // --------------------------------------------------------------------------------------------------
    // 定时触发（cron 绑定已发布版本）与运行终态回调
    // --------------------------------------------------------------------------------------------------

    /**
     * 保存自动化配置（定时 + 回调），仅管理权可改。
     * <p>
     * 定时只跑<b>已发布版本</b>——草稿变更不生效（与 API / 智能体触发同口径）；未发布时配置可保存，
     * 但触发时跳过并告警（让用户先把定时配好、发布后自然生效）。回调地址限 http/https，出站前过
     * {@link SsrfGuard}（内网地址拒绝，与 http 节点同口径）。
     *
     * @param body {scheduleEnabled?, cron?, timezone?, callbackUrl?, callbackSecret?}
     */
    /** 保存自动化配置（定时 + 回调 + webhook + 事件），仅管理权可改。 */
    public Map<String, Object> saveAutomation(String id, Map<String, Object> body) {
        return automationService().save(requireManage(id), body);
    }

    /** 自动化配置（含回调地址，读取同样要管理权）。 */
    public Map<String, Object> automationConfig(String id) {
        requireManage(id);
        return automationService().config(id);
    }

    /** 支持的事件类型注册表（第 4 期首源；新增源在此登记并由 WorkflowEventTriggerService 接线） */
    public static final Set<String> EVENT_TYPES = WorkflowAutomationService.EVENT_TYPES;

    /** 解析 event_triggers JSON 列（坏数据按未订阅处理）。 */
    static List<Map<String, Object>> parseEventTriggers(String json) {
        return WorkflowAutomationService.parseEventTriggers(json);
    }

    /** 定时触发扫描（ScheduleCenter 周期调用；守卫口径见 {@link WorkflowTriggerService#tickSchedules}）。 */
    public int tickSchedules() {
        return triggerService().tickSchedules(triggerHost);
    }

    /** 手动立即触发一次定时运行（管理权）：同步返回终态 run。 */
    public WorkflowRun runScheduleNow(String id) {
        return triggerService().runScheduleNow(triggerHost, id);
    }

    /** Webhook 入站触发（令牌即凭证，语义见 {@link WorkflowTriggerService#runByWebhook}）。 */
    public WorkflowRun runByWebhook(String token, Map<String, Object> inputs) {
        return triggerService().runByWebhook(triggerHost, token, inputs);
    }

    /** 事件触发运行（由 WorkflowEventTriggerService 派发）。 */
    public WorkflowRun runByEvent(String workflowId, Map<String, Object> inputs) {
        return triggerService().runByEvent(triggerHost, workflowId, inputs);
    }

    private WorkflowTriggerService triggerService;

    private WorkflowTriggerService triggerService() {
        if (triggerService == null) triggerService = new WorkflowTriggerService(workflowMapper, runMapper, projectService);
        return triggerService;
    }

    /** 事件触发派发的守卫（与定时同口径）：归属工作区已归档则拒绝。 */
    private void assertProjectArchived(Workflow row, String scene) {
        if (row.getProjectId() == null || row.getProjectId().isBlank()) return;
        Project proj = projectService.byId(row.getProjectId());
        if (proj != null && Project.STATUS_ARCHIVED.equals(proj.getStatus())) {
            throw new BizException("该工作流归属的工作区已归档：" + scene + "被拒绝（恢复工作区后再试）");
        }
    }

    /** 触发侧出口：建 run / 派发 / 执行都复用本类既有实现。 */
    private final WorkflowTriggerService.Host triggerHost = new WorkflowTriggerService.Host() {
        @Override
        public WorkflowMapper workflowMapper() {
            return workflowMapper;
        }

        @Override
        public Workflow requireManage(String id) {
            return WorkflowService.this.requireManage(id);
        }

        @Override
        public void assertProjectArchived(Workflow row, String scene) {
            WorkflowService.this.assertProjectArchived(row, scene);
        }

        @Override
        public void assertNoApprovalNode(WorkflowDsl dsl, String scene) {
            WorkflowService.assertNoApprovalNode(dsl, scene);
        }

        @Override
        public WorkflowDsl parseDsl(String dslText) {
            return WorkflowService.this.parseDsl(dslText);
        }

        @Override
        public Principal principalOf(String uid) {
            return Principal.ofUser(uid, userMapper, userRoleService);
        }

        @Override
        public WorkflowRun newRun(Workflow row, String dslText, String triggerType, String triggeredBy,
                                  String dslSource, Map<String, Object> inputs) {
            return WorkflowService.this.newRun(row, dslText, triggerType, triggeredBy, null,
                    row.getPublishedVersion(), dslSource, inputs);
        }

        @Override
        public WorkflowRunCtx newCtx(WorkflowRun run, Principal p, Map<String, Object> inputs) {
            WorkflowRunCtx ctx = WorkflowService.this.newCtx(run.getId(), p, inputs, null, null);
            stream.beginRun(run.getId(), run.getTriggeredBy());
            return ctx;
        }

        @Override
        public void installStreamSinks(String runId, WorkflowRunCtx ctx) {
            WorkflowService.this.installStreamSinks(runId, ctx);
        }

        @Override
        public void submitAsync(WorkflowRun run, WorkflowRunCtx ctx, Workflow row, WorkflowDsl dsl) {
            WorkflowService.this.submitAsync(run, ctx, row, dsl);
        }

        @Override
        public WorkflowRun executePublished(Workflow row, Principal p) {
            return execute(row, row.getPublishedDsl(), "schedule", row.getUid(), null, row.getPublishedVersion(),
                    "published", Map.of(), null, null, p);
        }
    };

}
