package com.wenqu.ai.agentx;

import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import io.agentscope.core.permission.PermissionContextState;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 每轮把生效的权限上下文同步到框架活状态（从 {@code AgentxTurnContext} 的按轮装配里调用）。
 *
 * <p><b>为什么需要它</b>：框架把 {@code permissionContext} 存在 {@code AgentState}（Redis）里，而
 * builder 上的 {@code permissionContext(...)} 只在<b>首次建态</b>时生效——改档位重建实例后，
 * AgentState 里还是旧的那份，于是「自动执行」改了半天仍然弹卡；部署修复后存量会话同样继续弹卡。
 * 这里在每轮开跑前按本轮策略比对并刷新，与 {@link AgentxTurnGateReset}「实例常驻、按轮重置」
 * 是同一条纪律，而不是在某一处打补丁。
 *
 * <p><b>只在真不同时才写</b>：框架写状态会检查未结算工具调用，无谓的每轮写既费 Redis 又容易在
 * 边界上失败。写失败时如实告警并沿用旧上下文——那条上下文是上一轮已实际生效的那份，不会凭空
 * 放大权限；下一轮开跑前会再试。
 */
@Slf4j
@RequiredArgsConstructor
public class AgentxPermissionContextSync {

    private final FrameworkSessions sessions;

    /** 按本轮策略刷新这条会话的框架权限上下文；没有本进程实例时不写（下一轮 openLocked 会按新策略重建）。 */
    public void sync(ChatCommand cmd, ExecutionPolicy policy) {
        String sessionId = cmd.getSessionId();
        if (sessionId == null || sessionId.isBlank()){ return; }
        String uid = cmd.getUserId() == null || cmd.getUserId().isBlank() ? "guest" : cmd.getUserId();
        var agent = sessions.agentOf(uid, sessionId);
        if (agent == null){ return; }
        PermissionContextState expected = AgentxPermissions.contextOf(policy, cmd.getGuestMcpServers(),
                agent.getToolkit(), AgentxTextUtil.canInteract(cmd));
        try {
            var state = agent.getDelegate().getAgentState(uid, sessionId);
            if (state == null || expected.equals(state.getPermissionContext())){ return; }
            agent.getDelegate().replacePermissionContext(uid, sessionId, expected);
            log.info("[agentx] 权限上下文已按本轮档位刷新 session={} policy={}", sessionId,
                    policy == null ? "null" : policy.describe());
        } catch (RuntimeException e) {
            log.warn("[agentx] 权限上下文刷新失败（沿用上一轮）session={} err={}", sessionId, e.toString());
        }
    }
}
