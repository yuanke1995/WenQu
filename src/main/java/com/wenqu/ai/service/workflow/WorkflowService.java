package com.wenqu.ai.service.workflow;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.ToolApproval;
import com.wenqu.ai.model.User;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.service.user.UserRoleService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.common.BatchResultVo;
import com.wenqu.ai.vo.workflow.WorkflowAutomationVo;
import com.wenqu.ai.vo.workflow.WorkflowConfigDefaultsVo;
import com.wenqu.ai.vo.workflow.WorkflowEventTriggerVo;
import com.wenqu.ai.vo.workflow.WorkflowListVo;
import com.wenqu.ai.vo.workflow.WorkflowPublishVo;
import com.wenqu.ai.vo.workflow.WorkflowRollbackVo;
import com.wenqu.ai.vo.workflow.WorkflowTemplateVo;
import com.wenqu.ai.vo.workflow.WorkflowUnpublishVo;
import com.wenqu.ai.vo.workflow.WorkflowValidateVo;
import com.wenqu.ai.vo.workflow.WorkflowVersionVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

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
 * <p>
 * 本类保留对外门面；各子域已拆到同包协作者：
 * 查询与可见性（{@link WorkflowQueryFacade}）、目录增删改（{@link WorkflowCatalogFacade}）、
 * 发布与版本（{@link WorkflowVersionFacade}）、委派编排转换（{@link WorkflowBlueprintFacade}）、
 * 运行入口（{@link WorkflowRunEntryFacade}）、执行内核（{@link WorkflowRunExecutor}）、
 * 异步派发（{@link WorkflowDispatchService}）、终态收口（{@link WorkflowRunSettler}）、
 * 恢复侧（{@link WorkflowRecoveryFacade}）、触发与自动化（{@link WorkflowTriggerFacade}）、
 * 运行记录读取（{@link WorkflowRunReadService}）。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkflowService {

    private final WorkflowQueryFacade queryFacade;
    private final WorkflowCatalogFacade catalogFacade;
    private final WorkflowVersionFacade versionFacade;
    private final WorkflowBlueprintFacade blueprintFacade;
    private final WorkflowRunEntryFacade runEntryFacade;
    private final WorkflowRecoveryFacade recoveryFacade;
    private final WorkflowTriggerFacade triggerFacade;
    private final WorkflowRunReadService runReadService;
    private final UserMapper userMapper;
    private final UserRoleService userRoleService;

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
    public WorkflowListVo listVisible() {
        return queryFacade.listVisible();
    }

    /** 详情（共享只读者也能加载画布）：附 myPermission/mine，回调密钥本体不外泄 */
    public Workflow getVisible(String id) {
        return queryFacade.getVisible(id);
    }

    /** 取一条工作流并要求管理权（创建者）；不存在与无权都按 404（不泄露存在性） */
    public Workflow requireManage(String id) {
        return queryFacade.requireManage(id);
    }

    /** 取一条工作流并要求读取权（创建者 / 共享读取 / 共享管理）；不存在与无权都按 404 */
    public Workflow requireRead(String id) {
        return queryFacade.requireRead(id);
    }

    /** 归属本人可管的工作流（不存在 / 无管理权返回 null）——市场上架附带绑定工作流用，不 fail-loud */
    public Workflow getOwnOrNull(String id) {
        return queryFacade.getOwnOrNull(id);
    }

    /** 新建（校验/归属口径见 {@link WorkflowCatalogService#create}）。 */
    public Workflow create(String name, String description, String dslText) {
        return create(name, description, dslText, null);
    }

    /** 带工作区归属的创建（workspaceId 为空=不挂工作区；非空必须属于本人，fail-loud） */
    public Workflow create(String name, String description, String dslText, String workspaceId) {
        return catalogFacade.create(name, description, dslText, workspaceId);
    }

    /** 更新：只改传了的字段；dsl 有变更时重新校验 */
    public Workflow update(String id, String name, String description, String dslText) {
        return update(id, name, description, dslText, null);
    }

    /** 带工作区归属的更新（workspaceId 非 null 才改；空串=解除关联） */
    public Workflow update(String id, String name, String description, String dslText, String workspaceId) {
        return catalogFacade.update(id, name, description, dslText, workspaceId);
    }

    /** 删除（本人的）：连带运行记录保留（审计与回放价值独立于定义存在） */
    public void delete(String id) {
        catalogFacade.delete(id);
    }

    /** 批量删除（仅本人创建的可删）：返回 {succeeded:[id], failed:[{id,name,error}]} */
    public BatchResultVo batchDelete(List<String> ids) {
        return catalogFacade.batchDelete(ids);
    }

    /** 批量发布：逐条复用单条发布语义；校验不过的条目进 failed 带原因 */
    public BatchResultVo batchPublish(List<String> ids, String note) {
        return catalogFacade.batchPublish(ids, note);
    }

    /** 批量下线：逐条已发布 → 草稿；非已发布条目进 failed 带原因（不静默跳过） */
    public BatchResultVo batchUnpublish(List<String> ids) {
        return catalogFacade.batchUnpublish(ids);
    }

    /** 校验 + 编译 dry-run（保存前/画布实时校验共用，语义见 {@link WorkflowCatalogService#validate}）。 */
    public WorkflowValidateVo validate(String dslText) {
        return catalogFacade.validate(dslText);
    }

    // --------------------------------------------------------------------------------------------------
    // 模板库 / 委派编排转工作流
    // --------------------------------------------------------------------------------------------------

    /** 内置模板清单（见 {@link WorkflowTemplates}）：dsl 字段画布/创建接口直接可用 */
    public List<WorkflowTemplateVo> templates() {
        return catalogFacade.templates();
    }

    /** 把智能体的委派编排一键转成工作流（语义与可见性口径见 {@link WorkflowAgentBlueprint}）。 */
    public Workflow createFromAgent(String agentId) {
        return blueprintFacade.createFromAgent(agentId);
    }

    // --------------------------------------------------------------------------------------------------
    // 发布与版本（草稿可改，已发布行为冻结；回滚 = 以历史版本 DSL 再发一版）
    // --------------------------------------------------------------------------------------------------

    /** 发布当前草稿为新版本（语义与校验顺序见 {@link WorkflowVersionService#publish}）。 */
    public WorkflowPublishVo publish(String id, String note) {
        return versionFacade.publish(id, note);
    }

    /** 下线（回到草稿态）：已发布版本记录保留。 */
    public WorkflowUnpublishVo unpublish(String id) {
        return versionFacade.unpublish(id);
    }

    /** 版本历史（新→旧；共享只读者可见）。 */
    public List<WorkflowVersionVo> listVersions(String id) {
        return versionFacade.listVersions(id);
    }

    /** 回滚 = 以历史版本 DSL 再发一版（不改写历史）。 */
    public WorkflowRollbackVo rollback(String id, int targetVersion) {
        return versionFacade.rollback(id, targetVersion);
    }

    // --------------------------------------------------------------------------------------------------
    // API 触发 / 智能体绑定（跑已发布版本）
    // --------------------------------------------------------------------------------------------------

    /** 外部 API Key 触发（语义见 {@link WorkflowRunEntryService#runByApi}）。 */
    public WorkflowRun runByApi(String workflowId, Map<String, Object> inputs, String apiKeyId) {
        return runEntryFacade.runByApi(workflowId, inputs, apiKeyId);
    }

    /** 外部调用方查运行记录：可见性口径与触发一致（不可见一律 404） */
    public WorkflowRun getRunForApi(String workflowId, String runId, String apiKeyId) {
        return runEntryFacade.getRunForApi(workflowId, runId, apiKeyId);
    }

    /** 智能体绑定的对话型运行（跑已发布版本，token 流式透传）。 */
    public WorkflowRun runForAgent(String workflowId, Map<String, Object> inputs, Principal p,
                                   Consumer<String> tokenSink) {
        return runEntryFacade.runForAgent(workflowId, inputs, p, tokenSink);
    }

    /** 智能体对话触发（带图片通道）：retrieval 节点完成图片编号后回调有序 URL 列表。 */
    public WorkflowRun runForAgent(String workflowId, Map<String, Object> inputs, Principal p,
                                   Consumer<String> tokenSink, Consumer<List<String>> imageSink) {
        return runForAgent(new AgentRunCmd(workflowId, inputs, p, tokenSink, imageSink, 0));
    }

    /** 智能体对话触发参数包（带图片通道与嵌套深度）。 */
    public record AgentRunCmd(String workflowId, Map<String, Object> inputs, Principal p,
                              Consumer<String> tokenSink, Consumer<List<String>> imageSink,
                              int wfDepth) {
    }

    /** 智能体对话触发（带嵌套深度，防环上限见 {@link WorkflowRunEntryService#runForAgent}）。 */
    public WorkflowRun runForAgent(AgentRunCmd cmd) {
        return runEntryFacade.runForAgent(cmd.workflowId(), cmd.inputs(), cmd.p(),
                cmd.tokenSink(), new WorkflowRunEntryFacade.AgentRunOptions(cmd.imageSink(), cmd.wfDepth()));
    }

    /** 同步调试运行：失败不抛（返回 status=failed 的 run，error 带原因）。 */
    public WorkflowRun run(String id, Map<String, Object> inputs) {
        return runEntryFacade.run(id, inputs);
    }

    /** 异步调试运行：创建即返回 queued，执行在派发池里跑。 */
    public WorkflowRun runAsync(String id, Map<String, Object> inputs) {
        return runEntryFacade.runAsync(id, inputs);
    }

    /** 取消排队中的运行（语义见 {@link WorkflowRunEntryService#cancelQueued}）。 */
    public WorkflowRun cancelQueuedRun(String workflowId, String runId) {
        return runEntryFacade.cancelQueuedRun(workflowId, runId);
    }

    /**
     * 节点表单「留空」时的展示值（登录用户可读）：只剩检索节点低分门的内置默认。
     */
    public WorkflowConfigDefaultsVo configDefaults() {
        return catalogFacade.configDefaults();
    }

    /** 审批裁决并恢复续跑（挂起-快照-短路重放，语义见 {@link WorkflowRecoveryService#approve}）。 */
    public WorkflowRun approveRun(String workflowId, String runId, boolean approved) {
        return recoveryFacade.approveRun(workflowId, runId, approved);
    }

    /** 失败检查点续跑（语义见 {@link WorkflowRecoveryService#resume}）。 */
    public WorkflowRun resumeRun(String workflowId, String runId) {
        return recoveryFacade.resumeRun(workflowId, runId);
    }

    /** 某次运行的待审批信息（前端审批卡）；无则返回 null。 */
    public ToolApproval pendingApproval(String workflowId, String runId) {
        return recoveryFacade.pendingApproval(workflowId, runId);
    }

    /** 挂起审批的孤儿记录回收（ScheduleCenter 周期调用，语义见 {@link WorkflowApprovalReaper#reapOrphans}）。 */
    public int reapApprovalOrphans() {
        return triggerFacade.reapApprovalOrphans();
    }

    /** 运行记录超期物理清理（挂起审批的 run 不删）。 */
    public int cleanupExpiredRuns(int retentionDays) {
        return triggerFacade.cleanupExpiredRuns(retentionDays);
    }

    /** 某工作流的运行记录（最近 50 条，新→旧）：读取权校验后按 started_at 倒序（共享只读者可见） */
    public List<WorkflowRun> listRuns(String workflowId) {
        return runReadService.listRuns(workflowId);
    }

    /** 单条运行记录（含完整 trace）：读取权校验 + run 归属该工作流（共享只读者可见） */
    public WorkflowRun getRun(String workflowId, String runId) {
        return runReadService.getRun(workflowId, runId);
    }

    /**
     * 订阅某次运行的进度流：读取权校验后，按 run 快照（当前状态 + 已产生 trace）订阅——
     * 订阅前完成的节点由快照回放补齐，已终态则回放后立即关闭（断线重连 / 迟到订阅都不丢时间线）。
     */
    public SseEmitter subscribeRunStream(String workflowId, String runId) {
        return runReadService.subscribeRunStream(workflowId, runId);
    }

    // --------------------------------------------------------------------------------------------------
    // 定时触发（cron 绑定已发布版本）与运行终态回调
    // --------------------------------------------------------------------------------------------------

    /** 保存自动化配置（定时 + 回调 + webhook + 事件），仅管理权可改。 */
    public WorkflowAutomationVo saveAutomation(String id, Map<String, Object> body) {
        return triggerFacade.saveAutomation(id, body);
    }

    /** 自动化配置（含回调地址，读取同样要管理权）。 */
    public WorkflowAutomationVo automationConfig(String id) {
        return triggerFacade.automationConfig(id);
    }

    /** 支持的事件类型注册表（第 4 期首源；新增源在此登记并由 WorkflowEventTriggerService 接线） */
    public static final Set<String> EVENT_TYPES = WorkflowTriggerFacade.EVENT_TYPES;

    /** 解析 event_triggers JSON 列（坏数据按未订阅处理）。 */
    static List<WorkflowEventTriggerVo> parseEventTriggers(String json) {
        return WorkflowTriggerFacade.parseEventTriggers(json);
    }

    /** 定时触发扫描（ScheduleCenter 周期调用；守卫口径见 {@link WorkflowTriggerService#tickSchedules}）。 */
    public int tickSchedules() {
        return triggerFacade.tickSchedules();
    }

    /** 手动立即触发一次定时运行（管理权）：同步返回终态 run。 */
    public WorkflowRun runScheduleNow(String id) {
        return triggerFacade.runScheduleNow(id);
    }

    /** Webhook 入站触发（令牌即凭证，语义见 {@link WorkflowTriggerService#runByWebhook}）。 */
    public WorkflowRun runByWebhook(String token, Map<String, Object> inputs) {
        return triggerFacade.runByWebhook(token, inputs);
    }

    /** 事件触发运行（由 WorkflowEventTriggerService 派发）。 */
    public WorkflowRun runByEvent(String workflowId, Map<String, Object> inputs) {
        return triggerFacade.runByEvent(workflowId, inputs);
    }
}
