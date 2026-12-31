package com.wenqu.ai.agentx;

import java.util.LinkedHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.springframework.stereotype.Component;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.subagent.SubAgentBranchRuntime;
import com.wenqu.ai.agent.subagent.SubAgentConsultService;
import com.wenqu.ai.agent.subagent.SubagentConversation;
import com.wenqu.ai.dto.ChatRequest;
import com.wenqu.ai.engine.RunEventType;
import com.wenqu.ai.service.agents.AgentService;
import com.wenqu.ai.service.session.SessionService;
import lombok.RequiredArgsConstructor;

/**
 * 子助手咨询执行：上下文构造、团队/直播桥接与咨询调用。
 */
@Component
@RequiredArgsConstructor
class WenquConsultRunner {

    private final AgentService agentService;
    private final SessionService sessionService;
    private final WenquAgentxPolicyService policyService;
    private final SubAgentConsultService consultService;
    private final SubAgentBranchRuntime branchRuntime;
    private final WenquAgentxBindings bindings;
    private final WenquAgentxCallerSupport callerSupport;

    /**
     * 这一位能不能派，以及派出去跑哪条通路。返回的是「给父轮模型的回报文本」，
     * 预算、去重、失败降级、引用编号回填都在 {@code SubAgentConsultService} 里（与问答侧同一个实现）。
     */
    Function<String, String> consultRun(String childAgentId, SubagentConversation conversation,
                                        ChatCommand cmd, AgentxTurnSlot slot) {
        return question -> consultOnce(childAgentId, conversation, cmd, slot, question);
    }

    /** 非阻塞咨询入口（框架 agent_spawn 用）：返回 future，由子 Run 收尾回调完成。 */
    Function<String, CompletableFuture<String>> consultRunAsync(String childAgentId,
                                                                 SubagentConversation conversation,
                                                                 ChatCommand cmd, AgentxTurnSlot slot) {
        return question -> consultOnceAsync(childAgentId, conversation, cmd, slot, question);
    }

    private CompletableFuture<String> consultOnceAsync(String childAgentId, SubagentConversation conversation,
                                                       ChatCommand cmd, AgentxTurnSlot slot, String question) {
        var t = slot.require();
        var hooks = t.hooks();
        var ctx = buildContext(childAgentId, cmd, t, hooks);
        Function<String, Runnable> intoText = buildStreamBridge(childAgentId, cmd, t);
        var runner = buildBranchRunner(cmd, t, intoText);
        return callerSupport.asCaller(hooks,
                () -> consultService.consultAsync(new SubAgentConsultService.ConsultReq(
                        hooks.consultLedger(), ctx, runner, t.pool()::registerConsultedSources,
                        childAgentId, question, conversation)));
    }

    private String consultOnce(String childAgentId, SubagentConversation conversation, ChatCommand cmd,
                               AgentxTurnSlot slot, String question) {
        var t = slot.require();
        var hooks = t.hooks();
        var ctx = buildContext(childAgentId, cmd, t, hooks);
        Function<String, Runnable> intoText = buildStreamBridge(childAgentId, cmd, t);
        var runner = buildBranchRunner(cmd, t, intoText);
        // runner=null 时咨询服务自己回一句「通道未就绪」给模型（可见降级），不 NPE 也不静默。
        // asCaller 罩住整次咨询：子轮是在这条弹性线程上「再起一整轮」的，身份与覆盖得跟着进去
        return callerSupport.asCaller(hooks,
                () -> consultService.consult(new SubAgentConsultService.ConsultReq(
                        hooks.consultLedger(), ctx, runner, t.pool()::registerConsultedSources,
                        childAgentId, question, conversation)));
    }

    private SubAgentConsultService.Ctx buildContext(String childAgentId, ChatCommand cmd,
                                                    AgentxTurnSlot.Turn t, WenquAgentxTools.TurnHooks hooks) {
        // 团队模式：会话行上的 team_enabled（不是系统配置）。根派出的成员会话持久、可回消息。
        String parentSession = cmd.getSessionId();
        boolean teamMode = sessionService.isTeamEnabled(parentSession) || cmd.isTeamMode();
        String rootId = cmd.getTeamRootSessionId() != null && !cmd.getTeamRootSessionId().isBlank()
                ? cmd.getTeamRootSessionId() : parentSession;
        var childAgent = agentService.resolveForTurn(childAgentId, null);
        String memberName = childAgent == null ? null : childAgent.getName();
        // 团队嵌套：孙代成员名带父路径（reviewer/checker），保证全树唯一与可寻址。
        if (memberName != null && cmd.getMemberSessionId() != null
                && cmd.getMemberName() != null && !cmd.getMemberName().isBlank()) {
            memberName = cmd.getMemberName() + "/" + memberName;
        }
        ChatRequest.Mention mention = cmd.firstAgentMention();
        return new SubAgentConsultService.Ctx(
                parentSession, t.turnId(), cmd.getUserId(), hooks.modelRef(),
                cmd.isGuestMode(), cmd.getSubagentDepth(),
                cmd.getAgentId() == null ? "" : cmd.getAgentId(),
                // @ 提及强制咨询那一位已经在上游强制注入过提示词；这里不再重复消费
                "",
                // 用户 @ 点名的那一位：本轮当场授权，执行期鉴权按它放行（与提示词/目标清单同一口径）
                mention == null ? "" : mention.getId(),
                // 「父 ∪ 子」口径的父侧：父轮本轮解析出的库级墙（内置问渠=默认库+手册库；
                // 普通登录轮=null 无墙，子轮随之不限库）
                t.scope() == null || t.scope().kbIds() == null
                        ? null : List.copyOf(t.scope().kbIds()),
                (consultedId, consultedName) -> t.channel().emit(
                        RunEventType.AGENT_CONSULTED,
                        JSON.toJSONString(Map.of("id", consultedId, "name", consultedName))),
                teamMode, rootId, memberName,
                // fork 语义只给直接子代：孙代由各自父轮再摘要，控制 token 成本
                (cmd.getSubagentDepth() == 0
                        ? sessionService.parentBriefOf(parentSession, 3000) : ""));
    }

    private Function<String, Runnable> buildStreamBridge(String childAgentId, ChatCommand cmd,
                                                         AgentxTurnSlot.Turn t) {
        // 子轮<b>正文</b>上翻：分支的 forwardProcess 白名单刻意不含 token/thinking（那些是「步骤」不是「正文」），
        // 所以父轮卡一直只显示「跑了 N 步」。这里补一条增量通道：子轮的 token/thinking 也包成
        // subagent_step 帧推给父轮通道——前端按 i（分支序号）与 agent 名字归到对应的派遣卡下面，
        // 与「过程」帧走同一个消费口，不新增协议。
        int branchIndex = Math.max(0, cmd.getSubagentDepth());
        String branchAgent = policyService.nameOfAgent(childAgentId);
        var liveFeed = bindings.liveFeed();
        if (liveFeed == null) {
            return null;
        }
        return sid -> liveFeed.listen(sid, (frameType, raw) -> {
            if (!"token".equals(frameType) && !"thinking".equals(frameType)) {
                return;
            }
            Object content = AgentxApprovalRules.frameContentOf(raw);
            if (content == null || String.valueOf(content).isEmpty()) {
                return;
            }
            Map<String, Object> step = new LinkedHashMap<>();
            step.put("i", branchIndex);
            step.put("agent", branchAgent);
            step.put("type", frameType);
            step.put("content", String.valueOf(content));
            step.put("branch", sid);
            t.channel().emit(RunEventType.SUBAGENT_STEP, JSON.toJSONString(step));
        });
    }

    private com.wenqu.ai.agent.subagent.BranchRunner buildBranchRunner(ChatCommand cmd, AgentxTurnSlot.Turn t,
                                                                       Function<String, Runnable> intoText) {
        var branchTurnRunner = bindings.branchTurnRunner();
        if (branchTurnRunner == null) {
            return null;
        }
        return branchRuntime.branchRunner(new SubAgentBranchRuntime.BranchSpec(
                branchTurnRunner, cmd.getSessionId(), t.turnId(),
                cmd.getUserId(), cmd.isGuestMode(), cmd.isApiKey(), t.channel().emitter(),
                t.policy() == null ? null : t.policy().approvalMode(), cmd.getSource(),
                intoText));
    }
}
