package com.wenqu.ai.agentx;

import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.config.ConfigDefaults;
import lombok.extern.slf4j.Slf4j;

/**
 * 框架引擎的轮级默认值与小判定：迭代上限、轮身份与成员会话判定、工具闸绑定与生命周期注册。
 * <p>从 {@code AgentscopeChatEngine} 拆出，收敛单类耦合与单方法复杂度。
 */
@Slf4j
@Component
public class AgentxTurnDefaults {

    private final AgentxEngineDepsA depsA;

    public AgentxTurnDefaults(AgentxEngineDepsA depsA) {
        this.depsA = depsA;
    }

    /** 单次模型调用的传输超时（秒）：固定平台值，不再随整轮预算设置飘。 */
    int modelCallTimeoutSeconds() {
        return 600;
    }

    /** 框架推理轮数上限（0 映射为 Integer.MAX_VALUE，框架不接受 <=0）。 */
    int maxItersForTurn() {
        int v = ConfigDefaults.CHAT_AGENTSCOPE_MAX_ITERS;
        return v <= 0 ? Integer.MAX_VALUE : v;
    }

    /** 本轮 turnId（Run 调度层写入命令对象）；没有时退回会话号。 */
    String turnIdOf(ChatCommand cmd) {
        String turnId = cmd.getTurnId();
        return turnId == null || turnId.isBlank() ? cmd.getSessionId() : turnId;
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
