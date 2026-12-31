package com.wenqu.ai.agentx;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.dto.ChatRequest;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import com.wenqu.ai.agent.subagent.SubagentConversation;
import com.wenqu.ai.agent.tool.ToolMountContext;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.service.agents.AgentService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.agents.ToolAssemblyService;

/**
 * 可派遣助手清单、派遣纪律与 @ 提及指令。
 */
@Component
class WenquAgentxSubagentService {

    private final AgentService agentService;
    private final SessionService sessionService;
    private final ToolAssemblyService toolAssembly;
    private final WenquAgentxPolicyService policyService;
    private final WenquConsultRunner consultRunner;
    private final AgentxDispatchDirective dispatchDirective = new AgentxDispatchDirective();

    /** 派遣判据需要的装配出口（mountContext 与 agentOf 都在本类）。 */
    private final AgentxDispatchDirective.Deps dispatchDeps = new AgentxDispatchDirective.Deps() {
        @Override
        public ToolMountContext mountContext(ChatCommand cmd, ExecutionPolicy policy) {
            return toolAssembly.mountContext(new ToolAssemblyService.MountRequest(
                    policyService.agentOf(cmd), cmd.getUserId(), cmd.isGuestMode(),
                    cmd.branchTurn(), cmd.getWfDepth(), (code, message) -> {
                    }, policy, cmd.getGuestMcpServers(), AgentxTextUtil.canInteract(cmd),
                    com.wenqu.ai.agent.tool.TurnProvenance.isDirectHuman(cmd) && !cmd.isPlanMode()));
        }

        @Override
        public Agent agentOf(ChatCommand cmd) {
            return policyService.agentOf(cmd);
        }
    };

    WenquAgentxSubagentService(AgentService agentService, SessionService sessionService,
                               ToolAssemblyService toolAssembly, WenquAgentxPolicyService policyService,
                               WenquConsultRunner consultRunner) {
        this.agentService = agentService;
        this.sessionService = sessionService;
        this.toolAssembly = toolAssembly;
        this.policyService = policyService;
        this.consultRunner = consultRunner;
    }

    /**
     * 可派遣的助手（派遣改由框架的 {@code agent_spawn} 驱使，问渠不再自己挂一把咨询工具）。
     * <p>清单 = 主智能体委派清单（未勾选为空即不派遣）+ 用户 @ 点名的那一位（本轮当场授权）。
     * 点名者必须进这份 target 清单：框架的 {@code agent_spawn} 只认这里登记的 id，漏了它就派不出去。
     */
    public List<WenquAgentxTools.SubagentTarget> consultSubagentTargets(ChatCommand cmd, ExecutionPolicy policy,
                                                                        AgentxTurnSlot slot) {
        if (!dispatchAllowed(cmd, policy)){ return List.of(); }
        Map<String, Agent> byId = new LinkedHashMap<>();
        for (Agent a : agentService.consultCandidates(cmd.getAgentId() == null ? "" : cmd.getAgentId())) {
            byId.put(a.getId(), a);
        }
        ChatRequest.Mention mention = cmd.firstAgentMention();
        if (mention != null && !byId.containsKey(mention.getId())
                && AgentxDispatchDirective.isConsultable(cmd, mention.getId(), agentService)) {
            Agent mentioned = agentService.resolveForTurn(mention.getId(), null);
            if (mentioned != null){ byId.put(mentioned.getId(), mentioned); }
        }
        List<WenquAgentxTools.SubagentTarget> out = new ArrayList<>(byId.size());
        for (Agent a : byId.values()) {
            String name = a.getName() == null ? a.getId() : a.getName();
            // 连续对话句柄必须按「这一次 spawn」新建，不能在 target 上只建一份：
            // 同一个助手可以被独立派两次（两条并行任务），共用一份句柄会把第二条并到第一条会话里。
            // 框架对 agent_send 复用同一个 SpawnedAgent，所以句柄挂在实例闭包里就能续上。
            out.add(new WenquAgentxTools.SubagentTarget(a.getId(), agentService.consultLine(a),
                    ignored -> {
                        var conversation = new SubagentConversation();
                        return new WenquConsultSubagent(a.getId(), name,
                                consultRunner.consultRunAsync(a.getId(), conversation, cmd, slot));
                    }));
        }
        return out;
    }

    /**
     * 派遣的两句纪律（助手清单本体由框架渲染在「## Subagents → Available agent ids」里，问渠不再抄一份）。
     */
    public String dispatchDiscipline() {
        return "\n\n## 派遣助手\n"
                + "遇到超出你手上资料、且明显落在某位助手职责范围内的问题，用 agent_spawn 派它去查"
                + "（agent_id 逐字取自清单里那一行，不要猜；它会带着自己的知识库查一遍再把结论与资料交回）。"
                + "几个问题互不依赖时，**在同一个 assistant step 里发多个 agent_spawn**，它们会并行执行，"
                + "不要一位一位串行等；同一位助手要追问或补数据，用 agent_send 续问，它会记得上一轮的结论，"
                + "不要再重新派一个同名的。"
                + "通用问题（常识、写作、建议）不要派——没有对应的助手，直接自己答。";
    }

    /**
     * @ 助手提及的强制咨询指令（用户在输入框点名「这一轮先问它」的那一位）。
     */
    public String agentMentionDirective(ChatCommand cmd, ExecutionPolicy policy) {
        return dispatchDirective.mentionDirective(cmd, policy,
                dispatchAllowed(cmd, policy), agentService);
    }

    /**
     * 派遣这一族的装配判据（提示词与挂载共用一份，不各判一遍）。
     */
    private boolean dispatchAllowed(ChatCommand cmd, ExecutionPolicy policy) {
        return dispatchDirective.allowed(cmd, policy, dispatchDeps);
    }
}
