package com.wenqu.ai.agentx;

import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.engine.ChatEngine;
import com.wenqu.ai.engine.RunChannel;
import lombok.extern.slf4j.Slf4j;

/**
 * 框架引擎一轮问答的启动流程协作者：开场解析、图片落盘、问题前置、槽位绑定、会话打开、
 * 轮上下文装配、提交与启动跟随。
 * <p>从 {@code AgentscopeChatEngine#chat} 拆出，收敛单类耦合与单方法复杂度。
 */
@Slf4j
@Component
public class AgentxChatFlowService {

    /**
     * 轮首用户改动对账最多等这么久：执行器拍完快照顺手 diff 很快，但大仓库可能慢；
     * 等不到就不注入（对账是增强，不能拖住每一轮）。快照本身仍在后台继续，轮末照常等齐。
     */
    private static final long DRIFT_NOTE_WAIT_MS = 3000L;

    private final AgentxEngineDepsA depsA;
    private final AgentxEngineDepsB depsB;
    private final AgentxEngineCoreChat chatCore;
    private final AgentxFollowCore followCore;
    private final AgentxBuildService buildService;
    private final AgentxTurnDefaults defaults;

    public AgentxChatFlowService(AgentxEngineDepsA depsA, AgentxEngineDepsB depsB,
                                 AgentxEngineCoreChat chatCore, AgentxFollowCore followCore,
                                 AgentxBuildService buildService, AgentxTurnDefaults defaults) {
        this.depsA = depsA;
        this.depsB = depsB;
        this.chatCore = chatCore;
        this.followCore = followCore;
        this.buildService = buildService;
        this.defaults = defaults;
    }

    /** 一轮问答的启动：走到提交成功即交给 launch 跟随；返回挂起/收尾结局。 */
    public ChatEngine.Outcome chat(ChatCommand cmd, RunChannel channel) {
        var prologue = chatCore.chatPrologue().begin(cmd, channel, chatCore.failLoudHandler()::fail);
        var turnChannel = prologue.channel();
        String ref = prologue.ref();
        if (ref == null){ return ChatEngine.Outcome.FINISHED; }
        var route = prologue.route();
        var policy = prologue.policy();
        var pool = depsA.tools().newPool(cmd, turnChannel.emitter());
        // 本轮改过用户存过的选择必须说出来；只登记降级不另发 WARN（否则同一原因上下各一条警示条）
        if (prologue.fallbackNotice() != null) {
            pool.registrar().degrade("modelFallback", prologue.fallbackNotice());
        }

        // 本轮身份（轮级互斥外壳已经登记好 turnId）：待办落库、任务清单留痕、步数预算归零都认它
        String turnId = defaults.turnIdOf(cmd);
        // 本轮生效策略一行看全（description 里已含档位/沙盒/审批/约束/可写根/禁用）
        log.info("[PERM] session={} turn={} source={} depth={} agent={} {}",
                cmd.getSessionId(), turnId, cmd.getSource(), cmd.getSubagentDepth(), cmd.getAgentId(),
                policy.describe());

        // 用户图片：落盘换 URL 并决定「原图要不要进模型」（判据与说明见 AgentxImageIntake）
        var intake = chatCore.imageIntake().process(cmd, ref, pool);
        // 问题先落库（必须早于 sessions.open，否则中途停止/刷新时会话被当成空会话隐藏）
        var prelude = chatCore.turnPrelude().prepare(cmd, channel, turnId, intake.urls());
        if (prelude.stopped()){ return ChatEngine.Outcome.FINISHED; }

        var bound = chatCore.slotBinder().bind(new AgentxTurnSlotBinder.BindSpec(
                cmd, turnChannel, pool, policy, ref, turnId,
                () -> depsB.consultService().newLedger()));
        var slot = bound.slot();
        var hooks = bound.hooks();
        var changes = bound.changes();
        // 智能体绑定一次解析：实例重建判据、人设、技能白名单三处共用同一份
        var opened = chatCore.sessionOpener().open(new AgentxSessionOpener.OpenSpec(
                cmd, ref, route, policy, hooks, slot, turnId, pool, turnChannel, buildService::buildAgent));
        var session = opened.session();
        var binding = opened.binding();
        // 权限上下文按本轮档位同步到框架活状态：builder 的 permissionContext 只在首次建态生效，
        // 改档位重建实例或部署新规则后，AgentState 里仍是旧的那份，会让「自动执行」继续弹卡。
        chatCore.permissionContextSync().sync(cmd, policy);
        // 暖场（事件日志换代 + 归档失败残留）与三道按轮闸归零由 turnContext.assemble 统一做。
        var assembled = chatCore.turnContext().assemble(new AgentxTurnContext.AssembleSpec(
                cmd, session, turnChannel, hooks, bound.spills(), binding, turnId, intake.imgNote(),
                intake.chatSeesImages(), intake.images(), pool,
                () -> depsB.turnChangeService().driftNote(cmd.getSessionId(), changes, DRIFT_NOTE_WAIT_MS)));
        slot.noteGoalActive(assembled.goalActive());
        var current = chatCore.turnSubmit().submit(new AgentxTurnSubmit.SubmitSpec(
                cmd, session, turnChannel, policy, turnId, assembled.modelInput(), assembled.multimodal()));
        AgentxFollowRunner.FollowOutcome outcome = followCore.turnLauncher().launch(
                new AgentxTurnLauncher.LaunchSpec(
                        session, cmd, turnChannel, pool, route, hooks, turnId,
                        assembled.historyBefore(), assembled.startCursor(), prelude.userMessageId(), current,
                        assembled.recording(), slot, binding.contextWindow()));
        return outcome == AgentxFollowRunner.FollowOutcome.SUSPENDED
                ? ChatEngine.Outcome.SUSPENDED : ChatEngine.Outcome.FINISHED;
    }
}
