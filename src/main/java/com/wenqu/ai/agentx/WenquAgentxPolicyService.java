package com.wenqu.ai.agentx;

import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.service.agents.AgentService;
import com.wenqu.ai.service.workspace.WorkspaceService;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.agents.ToolAssemblyService;
import com.wenqu.ai.service.workflowtool.WorkflowToolService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 本轮权限档位、智能体解析与工具步数/停止判据。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class WenquAgentxPolicyService {

    /**
     * API Key 轮次禁用的沙盒/文件/命令工具（框架原生名 + 问渠 run_code）。
     * <p>Key 只开放问答链路：知识检索、引用、历史这些照常；一旦允许文件或命令，
     * 集成方就能借代表账号在服务器容器里读写/执行，超出 Key 的设计能力。
     */
    private static final Set<String> API_KEY_DENIED_TOOLS = Set.of(
            "run_code", "read_file", "write_file", "edit_file", "execute",
            "shell", "shell_execute", "list_files", "grep_files", "glob_files",
            "ls", "deliver_artifact", "ssh_exec", "ssh_list_aliases");

    private final AgentService agentService;
    private final SessionService sessionService;
    private final WorkspaceService projectService;
    private final ToolAssemblyService toolAssembly;
    private final ConfigService configService;
    private final ChatRunRuntime runtime;
    private final WorkflowToolService workflowToolService;

    /** 本轮的智能体行（无智能体绑定返回 null＝按平台默认档与使用者可见范围走）。 */
    public Agent agentOf(ChatCommand cmd) {
        if (cmd.getAgentId() == null || cmd.getAgentId().isBlank()) {
            return null;
        }
        return agentService.resolveForTurn(cmd.getAgentId(), cmd.getAgentConfigOverride());
    }

    /**
     * 平台默认作答智能体 id（未设返回 null）。
     */
    public String defaultAgentId() {
        Agent a = agentService.defaultAgent();
        return a == null ? null : a.getId();
    }

    /**
     * 本轮是否「不使用知识库」（{@code c_ai_agent.knowledge_disabled=1}，纯角色智能体）。
     */
    public boolean knowledgeDisabledFor(ChatCommand cmd) {
        // 会话覆盖 > 智能体：给每个会话一个自己的“是否检索知识库”开关（连内置问渠也能关）。
        Boolean override = sessionService.knowledgeDisabledOf(cmd.getSessionId());
        if (override != null) { return override; }
        Agent a = agentOf(cmd);
        if (a != null) { return blocksKnowledge(a); }
        // 无智能体绑定的 project 工作区作答者 = 工作区智能体（.wenqu/AGENTS.md）：
        // 默认不挂平台知识库检索工具（工作区自己的 knowledge/ 另算），避免又落回问渠的默认库检索。
        // conversation 工作区（快速对话）空 agentId 会由平台默认问渠兜底，a != null，不走这里。
        return isProjectPurposeWorkspace(cmd.getSessionId());
    }

    /** 会话是否在 project 工作区（不是快速对话）。 */
    private boolean isProjectPurposeWorkspace(String sessionId) {
        try {
            var s = sessionService.sessionById(sessionId);
            if (s == null || s.getWorkspaceId() == null || s.getWorkspaceId().isBlank()){ return false; }
            var p = projectService.byId(s.getWorkspaceId());
            return p != null && com.wenqu.ai.model.Workspace.PURPOSE_WORKSPACE.equals(p.getPurpose());
        } catch (RuntimeException e) {
            return false;
        }
    }

    public static boolean blocksKnowledge(Agent a) {
        return a != null && Integer.valueOf(1).equals(a.getKnowledgeDisabled());
    }

    public ChatRunRuntime runtime() {
        return runtime;
    }

    /** 本轮权限档位（装配判据、执行守卫与框架权限系统三处读同一份解析）。 */
    public ExecutionPolicy policyFor(ChatCommand cmd) {
        String sessionPreset = cmd.getSessionId() == null ? null
                : sessionService.permissionPresetOf(cmd.getSessionId());
        ExecutionPolicy policy = toolAssembly.resolvePermissionPolicy(agentOf(cmd), sessionPreset,
                cmd.getInheritedApprovalMode(), cmd.isGuestMode());
        // 团队成员不得越过根会话的能力上限：以根会话当前生效策略为封顶，取更严的沙盒/审批、并集 deny。
        if (cmd.getMemberSessionId() != null && !cmd.getMemberSessionId().isBlank()) {
            policy = capToTeamRoot(cmd, policy);
        }
        if (!cmd.isApiKey()) {
            return policy;
        }
        // API Key 只开放问答：把文件/命令工具按名禁用。装配侧（allowsTool）与执行闸
        // （AgentxFrameworkToolGate.permits）读的是同一份 deny，框架原生工具也拦得住。
        Set<String> deny = new LinkedHashSet<>(policy.deny());
        deny.addAll(API_KEY_DENIED_TOOLS);
        return new ExecutionPolicy(
                policy.preset(), policy.sandboxMode(), policy.approvalMode(),
                policy.enforcement(), policy.writableRoot(), Set.copyOf(deny));
    }

    /**
     * 把成员轮的策略钳到根会话当前生效策略之下：沙盒取更严档、审批取更严档、deny 取并集。
     * 根会话解析不到时原样返回（fail-open 会放大权限，故这里选择“查不到就不额外收紧”，
     * 但根会话本身已受它自己的策略约束，成员默认也继承 cmd.inheritedApprovalMode）。
     */
    private ExecutionPolicy capToTeamRoot(ChatCommand cmd, ExecutionPolicy memberPolicy) {
        try {
            String root = cmd.getTeamRootSessionId();
            if (root == null || root.isBlank()) {
                var ms = sessionService.sessionById(cmd.getMemberSessionId());
                root = ms == null ? null : ms.getRootSessionId();
            }
            boolean isRootItself = root != null && root.equals(cmd.getSessionId());
            if (root == null || root.isBlank()) {
                return memberPolicy;
            }
            var rootSession = sessionService.sessionById(root);
            if (rootSession == null) {
                return memberPolicy;
            }
            // 根会话这一轮的作答方从哪来：优先用本轮真正生效的智能体：
            //   ① 这一轮本身就是根会话（自己派成员）→ cmd.agentId 就是用户左下角选的那一位；
            //   ② 从成员回溯到根（成员轮）→ 只能读会话行那份快照。
            String rootAgentId = isRootItself ? cmd.getAgentId() : rootSession.getAgentId();
            Agent rootAgent = agentService.resolveForTurn(rootAgentId, null);
            String rootPreset = sessionService.permissionPresetOf(root);
            if (rootHasNoPolicy(rootAgent, rootPreset)) {
                log.info("[PERM] 根会话没有作答方也没有档位，成员策略原样生效（不做封顶）: member={} root={} "
                                + "memberAgent={}({})", cmd.getMemberSessionId(), root, cmd.getAgentId(),
                        memberPolicy.approvalMode());
                return memberPolicy;
            }
            var rootPolicy = toolAssembly.resolvePermissionPolicy(rootAgent, rootPreset, null, false);
            if (rootPolicy == null) {
                return memberPolicy;
            }
            var capped = capPolicy(memberPolicy, rootPolicy);
            if (!AgentxApprovalRules.sameApproval(memberPolicy, capped)) {
                log.info("[PERM] 成员审批档被根会话封顶: member={} root={} memberAgent={}({}) rootAgent={}({}) "
                                + "memberApproval={} → {}（取更严的一侧；要免确认就放宽根会话的结果）",
                        cmd.getMemberSessionId(), root, cmd.getAgentId(),
                        memberPolicy.approvalMode(), rootAgentId, rootPolicy.approvalMode(),
                        memberPolicy.approvalMode(), capped.approvalMode());
            }
            return capped;
        } catch (RuntimeException e) {
            return memberPolicy;
        }
    }

    /** 纯函数：成员策略 ∩ 根策略（实现见 {@link AgentxApprovalRules#capPolicy}）。 */
    static ExecutionPolicy capPolicy(ExecutionPolicy memberPolicy, ExecutionPolicy rootPolicy) {
        return AgentxApprovalRules.capPolicy(memberPolicy, rootPolicy);
    }

    /** 根会话是否「根本没有自己的策略」（实现见 {@link AgentxApprovalRules#rootHasNoPolicy}）。 */
    static boolean rootHasNoPolicy(Agent rootAgent, String rootPreset) {
        return AgentxApprovalRules.rootHasNoPolicy(rootAgent, rootPreset);
    }

    public int maxToolSteps(ChatCommand cmd) {
        return toolAssembly.maxToolSteps(agentOf(cmd), cmd.getSubagentDepth());
    }

    /** 审批等待上限（审批卡挂起多久算超时）。 */
    long approvalTimeoutMs() {
        return configService.getInt("chat.approvalTimeoutMs", 600000);
    }

    public boolean stopRequested(ChatCommand cmd) {
        return runtime.turnStopRequested(cmd.getSessionId());
    }

    /**
     * 工作流工具的发布态指纹：workflowTools 只存 id，发布/回滚/改名都不动 agent.update_time，
     * 必须由 bindingOf 并进实例键，才能让同一会话下一轮重挂工具。
     */
    public String workflowBindingFingerprint(Agent agent) {
        return workflowToolService == null ? "" : workflowToolService.bindingFingerprint(agent);
    }

    /** 智能体显示名（拿不到就空串）：只用于把子轮正文归到对应的派遣卡下面。 */
    String nameOfAgent(String agentId) {
        try {
            Agent a = agentService == null ? null : agentService.findReadable(agentId);
            return a == null || a.getName() == null ? "" : a.getName();
        } catch (RuntimeException e) {
            return "";
        }
    }
}
