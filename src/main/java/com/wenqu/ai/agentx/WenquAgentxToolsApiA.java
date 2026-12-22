package com.wenqu.ai.agentx;

import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import com.wenqu.ai.agent.subagent.SubAgentBranchRuntime;
import com.wenqu.ai.agentx.team.TeamMemberLiveFeed;
import com.wenqu.ai.model.Agent;

/**
 * WenquAgentxTools 公共 API 第一层：绑定、权限策略、智能体解析与引用池。
 */
public abstract class WenquAgentxToolsApiA {

    protected final WenquAgentxBindings bindings;
    protected final WenquAgentxPolicyService policyService;
    protected final WenquAgentxPoolFactory poolFactory;

    protected WenquAgentxToolsApiA(WenquAgentxBindings bindings, WenquAgentxPolicyService policyService,
                                   WenquAgentxPoolFactory poolFactory) {
        this.bindings = bindings;
        this.policyService = policyService;
        this.poolFactory = poolFactory;
    }

    /** 装配期绑定后台轮直播台（与分支执行器共用同一份，启动期一次）。 */
    public void bindLiveFeed(TeamMemberLiveFeed feed) {
        bindings.bindLiveFeed(feed);
    }

    /** 本轮的根会话放行作用域键；供框架原生工具护栏与装配层共用。 */
    public String toolGrantScope(ChatCommand cmd) {
        return bindings.toolGrantScope(cmd);
    }

    /** 这个工具是否已在当前根会话被用户放行（跨子助手/团队成员）。 */
    public boolean toolGranted(String grantScope, String toolName) {
        return bindings.toolGranted(grantScope, toolName);
    }

    /** 收掉用户机器上的浏览器窗口（没有在跑的执行器时是空操作）。 */
    public void closeLocalBrowser(String uid) {
        bindings.closeLocalBrowser(uid);
    }

    /** 由 {@code AgentxConfiguration} 在装配期登记：{@code ChatService::chat}（含轮级互斥外壳的那个入口）。 */
    public void bindBranchTurn(SubAgentBranchRuntime.TurnRunner runner) {
        bindings.bindBranchTurn(runner);
    }

    /** 本轮的智能体行（无智能体绑定返回 null＝按平台默认档与使用者可见范围走）。 */
    public Agent agentOf(ChatCommand cmd) {
        return policyService.agentOf(cmd);
    }

    /** 平台默认作答智能体 id（未设返回 null）。 */
    public String defaultAgentId() {
        return policyService.defaultAgentId();
    }

    /** 本轮是否「不使用知识库」（{@code c_ai_agent.knowledge_disabled=1}，纯角色智能体）。 */
    public boolean knowledgeDisabledFor(ChatCommand cmd) {
        return policyService.knowledgeDisabledFor(cmd);
    }

    /** {@link #knowledgeDisabledFor} 的纯判定（智能体行 → 是否整条跳过检索链路）。 */
    public static boolean blocksKnowledge(Agent a) {
        return WenquAgentxPolicyService.blocksKnowledge(a);
    }

    /** 问答侧那套通道/账本/总线单点（重启续跑要拿它建一条没有观众的通道）。 */
    public ChatRunRuntime runtime() {
        return policyService.runtime();
    }

    /** 本轮权限档位（装配判据、执行守卫与框架权限系统三处读同一份解析）。 */
    public ExecutionPolicy policyFor(ChatCommand cmd) {
        return policyService.policyFor(cmd);
    }

    /** 纯函数：成员策略 ∩ 根策略（实现见 {@link AgentxApprovalRules#capPolicy}）。 */
    static ExecutionPolicy capPolicy(ExecutionPolicy memberPolicy, ExecutionPolicy rootPolicy) {
        return WenquAgentxPolicyService.capPolicy(memberPolicy, rootPolicy);
    }

    /** 根会话是否「根本没有自己的策略」（实现见 {@link AgentxApprovalRules#rootHasNoPolicy}）。 */
    static boolean rootHasNoPolicy(Agent rootAgent, String rootPreset) {
        return WenquAgentxPolicyService.rootHasNoPolicy(rootAgent, rootPreset);
    }

    /** 本轮的工具步数上限（0=不限制）。 */
    public int maxToolSteps(ChatCommand cmd) {
        return policyService.maxToolSteps(cmd);
    }

    /** 审批等待上限（审批卡挂起多久算超时）。 */
    long approvalTimeoutMs() {
        return policyService.approvalTimeoutMs();
    }

    /** 用户是否已点「停止本轮」：问答侧那套把手是唯一的判据。 */
    public boolean stopRequested(ChatCommand cmd) {
        return policyService.stopRequested(cmd);
    }

    /** 工作流工具的发布态指纹。 */
    public String workflowBindingFingerprint(Agent agent) {
        return policyService.workflowBindingFingerprint(agent);
    }

    /** 本轮的引用池（编号唯一真源仍是 {@code TurnSourceRegistry}，本类不另写一份）。 */
    public WenquSourcePool newPool(ChatCommand cmd, SseEmitter emitter) {
        return poolFactory.newPool(cmd, emitter);
    }
}
