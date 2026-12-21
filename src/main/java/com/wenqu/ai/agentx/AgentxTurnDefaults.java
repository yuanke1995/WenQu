package com.wenqu.ai.agentx;

import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.chat.TurnHandle;
import com.wenqu.ai.agent.chat.TurnRegistry;
import com.wenqu.ai.agentx.turn.TurnInteractionCoordinator.PendingKind;
import com.wenqu.ai.config.ConfigDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 框架引擎的轮级默认值与小判定：超时/迭代上限/等待预算、轮身份与成员会话判定、工具闸绑定与生命周期注册。
 * <p>从 {@code AgentscopeChatEngine} 拆出，收敛单类耦合与单方法复杂度。
 */
@Slf4j
@Component
public class AgentxTurnDefaults {

    /** 整轮不截断（{@code chat.sseTimeoutMs}=0）时，单把工具仍保留的超时（秒）。 */
    private static final int UNLIMITED_TOOL_SECONDS = 7200;

    private final AgentxEngineDepsA depsA;

    public AgentxTurnDefaults(AgentxEngineDepsA depsA) {
        this.depsA = depsA;
    }

    /** 本轮墙钟上限（秒），恒定取问答侧 SSE 超时。 */
    int turnSeconds() {
        int ms = depsA.configService().getInt("chat.sseTimeoutMs", 0);
        return ms <= 0 ? UNLIMITED_TOOL_SECONDS : Math.max(30, ms / 1000);
    }

    /** 框架推理轮数上限（0 映射为 Integer.MAX_VALUE，框架不接受 <=0）。 */
    int maxItersForTurn() {
        int v = ConfigDefaults.CHAT_AGENTSCOPE_MAX_ITERS;
        return v <= 0 ? Integer.MAX_VALUE : v;
    }

    /** 各形态的等待预算：提问/计划/工具审批各走独立配置键。 */
    long pendingBudgetMs(PendingKind kind) {
        return switch (kind) {
            case PLAN -> depsA.configService().getLong("chat.planTimeoutMs", 3600000L);
            case ASK -> depsA.configService().getLong("chat.askTimeoutMs", 3600000L);
            case APPROVAL -> depsA.configService().getLong("chat.approvalTimeoutMs", 600000L);
        };
    }

    /** 提问卡的等待预算（ASK 档）。 */
    long askBudgetMs() {
        return pendingBudgetMs(PendingKind.ASK);
    }

    /** 本轮 turnId（轮级互斥外壳登记的）；外壳没登记时退回会话号。 */
    String turnIdOf(ChatCommand cmd) {
        TurnHandle handle = TurnRegistry.handle(cmd.getSessionId());
        return handle == null ? cmd.getSessionId() : handle.turnId();
    }

    /** 团队是否对本轮生效（根开启 / 成员轮）。 */
    boolean teamActive(ChatCommand cmd) {
        try {
            return cmd.isTeamMode() || depsA.sessionService().isTeamEnabled(cmd.getSessionId());
        } catch (RuntimeException e) {
            return cmd.isTeamMode();
        }
    }

    /** 这一轮是不是「团队成员会话」（决定要不要挂直播抄送）。 */
    boolean isTeamMemberSession(ChatCommand cmd) {
        if (cmd.getMemberSessionId() != null && !cmd.getMemberSessionId().isBlank()){ return true; }
        try {
            var s = depsA.sessionService().sessionById(cmd.getSessionId());
            return s != null && com.wenqu.ai.service.session.SessionService.KIND_TEAM.equals(s.getKind());
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 把本轮的工具卡记录器交给框架工具档位闸。 */
    void bindFrameworkToolGate(ChatCommand cmd, AgentxTurnRecording recording) {
        var gate = depsA.sessions().frameworkToolGate(depsA.sessions().key(cmd));
        if (gate != null) {
            gate.bindRecording(recording);
        }
    }

    /** 启动自检：框架会话状态存储的 Redis 必须在服务对外之前就位。 */
    void registerMemoryConfigHotReload() {
        depsA.configService().addChangeListener(changed -> {
            if (changed == null || changed.isEmpty()){ return; }
            if (changed.stream().anyMatch(k -> k.startsWith("memory."))) {
                depsA.sessions().markAllConfigStale();
                log.info("[agentx] 记忆配置已变更 {}，活跃会话下一轮重建实例", changed);
            }
        });
    }
}
