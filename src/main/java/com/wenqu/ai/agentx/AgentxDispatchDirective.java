package com.wenqu.ai.agentx;

import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import com.wenqu.ai.dto.ChatRequest;
import com.wenqu.ai.service.agents.AgentService;

import java.util.List;

/**
 * 「@ 提及某位助手」的派遣指令拼装（从 {@link WenquAgentxTools} 抽出）。
 *
 * <p>用户点了名，模型就必须照办或者如实说明为什么办不了——不能一声不响。所以三种结局各自有明确文本：
 * 未授权委派 → 如实告诉用户；已授权 → 用 agent_spawn 把落在它职责内的问题交过去；
 * 助手根本不存在 → 不注入任何指令（点了不存在的名字不该让模型凭空编一段）。
 *
 * <p>拆出来的理由：这是一段「用户意图 → 提示词」的纯拼装，与工具装配和权限判定无关；
 * 放在工具类里时，改文案要在装配代码里翻找。
 */
final class AgentxDispatchDirective {

    /** 团队嵌套深度上限：lead(0)→成员(1) 可再派一层（reviewer/checker=2），与框架 MAX_SPAWN_DEPTH=3 对齐且留余量。 */
    private static final int TEAM_MAX_DEPTH = 2;

    /** 框架派遣工具的裸名（问渠不注册它，只按名判黑名单） */
    private static final String FRAMEWORK_SPAWN_TOOL = "agent_spawn";

    /** 派遣判据所需的工具装配/智能体读取出口（由工具类传入，不在这里重造依赖）。 */
    interface Deps {
        com.wenqu.ai.agent.tool.ToolMountContext mountContext(ChatCommand cmd,
                                                              com.wenqu.ai.agent.permission.ExecutionPolicy policy);

        com.wenqu.ai.model.Agent agentOf(ChatCommand cmd);
    }

    AgentxDispatchDirective() {}

    /**
     * 这一位能不能派（装配判据，提示词与挂载共用一份）：
     * 分支轮不派（防乘数扇出）、游客不派、审批 off 不派、只读档不派、按名黑名单不派。
     */
    boolean allowed(ChatCommand cmd, ExecutionPolicy policy, Deps deps) {
        if (cmd.isGuestMode()){ return false; }
        boolean teamMember = isTeamMember(cmd);
        // 非团队的子轮不许再派（防乘数扇出）；团队成员允许继续派，受深度上限约束（框架 agent_spawn 硬上限 3）。
        if (cmd.branchTurn() && !teamMember){ return false; }
        if (teamMember && cmd.getSubagentDepth() >= TEAM_MAX_DEPTH){ return false; }
        return policyAllowsDispatch(deps.mountContext(cmd, policy), teamMember);
    }

    private static boolean isTeamMember(ChatCommand cmd) {
        return cmd.isTeamMode() && cmd.getMemberSessionId() != null && !cmd.getMemberSessionId().isBlank();
    }

    /** 工具面判据：总开关、审批档、只读档、按名黑名单。 */
    private static boolean policyAllowsDispatch(com.wenqu.ai.agent.tool.ToolMountContext mc,
                                                boolean teamMember) {
        if (!mc.masterOn() || mc.approvalOff()){ return false; }
        // 成员的审批档是 ask 时不因此禁止其继续派：团队里有人在看面板，不能按“没人答”处理。
        if (mc.branchTurn() && mc.approvalAsk() && !teamMember){ return false; }
        var p = mc.permissionPolicy();
        if (p != null && p.sandboxMode() == com.wenqu.ai.agent.permission.SandboxMode.READ_ONLY){ return false; }
        return !mc.deniesTool(FRAMEWORK_SPAWN_TOOL);
    }

    /**
     * 拼装 @ 提及的派遣指令；空串=没有可注入的指令。
     *
     * @param allowed 本轮是否允许派遣（由工具类的装配判据算好传入，不在这里重判）
     */
    String mentionDirective(ChatCommand cmd, ExecutionPolicy policy, boolean allowed,
                            AgentService agentService) {
        ChatRequest.Mention m = firstAgentMention(cmd);
        if (m == null || !allowed){ return ""; }
        String shown = m.getName() == null || m.getName().isBlank() ? m.getId() : m.getName();
        if (!isConsultable(cmd, m.getId(), agentService)){ return notAuthorized(shown, agentService, m.getId()); }
        return directive(m.getId(), shown);
    }

    /** 多个 @ 取第一个，与轮级委派同一口径。 */
    private static ChatRequest.Mention firstAgentMention(ChatCommand cmd) {
        List<ChatRequest.Mention> ms = cmd.getMentions();
        if (ms == null){ return null; }
        for (ChatRequest.Mention m : ms) {
            if (m != null && "agent".equals(m.getType()) && m.getId() != null && !m.getId().isBlank()){ return m; }
        }
        return null;
    }

    private static boolean isConsultable(ChatCommand cmd, String id, AgentService agentService) {
        String self = cmd.getAgentId() == null ? "" : cmd.getAgentId();
        return agentService.consultCandidates(self).stream().anyMatch(a -> id.equals(a.getId()));
    }

    /** 助手存在但不在委派清单里：用户点了名，不能一声不响；助手根本不存在则不注入任何指令。 */
    private static String notAuthorized(String shown, AgentService agentService, String id) {
        if (agentService.resolveForTurn(id, null) == null){ return ""; }
        return "\n（用户点名要求本轮先咨询助手「" + shown + "」，但当前智能体的委派清单里没有这一位："
                + "请如实告诉用户它未被授权委派，不要假装咨询过它。）";
    }

    private static String directive(String id, String shown) {
        return "\n（用户点名要求本轮先咨询助手「" + shown + "」：请用 agent_spawn 把与本题相关、"
                + "落在它职责内的问题交给它查（agent_id 逐字用「" + id + "」），"
                + "拿到它的结论与资料后再综合作答；它答不了的部分你自己补。）";
    }
}
