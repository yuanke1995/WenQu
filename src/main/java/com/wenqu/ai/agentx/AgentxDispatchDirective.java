package com.wenqu.ai.agentx;

import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import com.wenqu.ai.dto.ChatRequest;
import com.wenqu.ai.service.agents.AgentService;

/**
 * 「@ 提及某位助手」的派遣指令拼装（从 {@link WenquAgentxTools} 抽出）。
 *
 * <p>用户点名视为本轮当场授权，不受智能体自身的委派清单（{@code subAgentIds}）限制：
 * 助手可读且未停用、又不是当前作答方自己 → 用 agent_spawn 把落在它职责内的问题交过去；
 * 查无此人/不可用/就是自己 → 不注入任何指令（点了不存在的名字不该让模型凭空编一段）。
 * 入参校验（{@code ChatRequestValidator}）已先挡掉不存在/不可读/已停用的点名。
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
        // 分支轮与团队成员轮都没有可应答的审批通道：ask 档下派遣同样不挂，避免弹无人应答的确认卡。
        if (mc.approvalAsk() && (mc.branchTurn() || teamMember)){ return false; }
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
        ChatRequest.Mention m = cmd.firstAgentMention();
        if (m == null || !allowed){ return ""; }
        String shown = m.getName() == null || m.getName().isBlank() ? m.getId() : m.getName();
        if (!isConsultable(cmd, m.getId(), agentService)){ return ""; }
        return directive(m.getId(), shown);
    }

    /** @ 点名是本轮当场授权：只要可读且未停用、且不是点名当前作答方自己，就不查委派清单。 */
    static boolean isConsultable(ChatCommand cmd, String id, AgentService agentService) {
        String self = cmd.getAgentId() == null ? "" : cmd.getAgentId();
        if (id == null || id.isBlank() || id.equals(self)){ return false; }
        return agentService.resolveForTurn(id, null) != null;
    }

    private static String directive(String id, String shown) {
        return "\n（用户点名要求本轮先咨询助手「" + shown + "」：请用 agent_spawn 把与本题相关、"
                + "落在它职责内的问题交给它查（agent_id 逐字用「" + id + "」），"
                + "拿到它的结论与资料后再综合作答；它答不了的部分你自己补。）";
    }
}
