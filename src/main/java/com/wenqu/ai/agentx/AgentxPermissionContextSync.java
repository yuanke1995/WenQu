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

    /**
     * 活轮内的同一份权限上下文：只在内存里的 {@code AgentState} 上替换，不写会话日志。
     *
     * <p><b>为什么不能调 {@link #sync}</b>：这一轮还开着时框架占着会话写租约，{@code replacePermissionContext}
     * 会以 {@code Session already has an active writer} 失败。工具执行前的权限裁决读的是同一份活状态
     * （{@code FileSystemToolGate} 的拒绝后自愈就只改内存、不落库），所以这里也只改内存，下一轮开轮时
     * 的 {@link #sync} 会按当时档位把结果落库。
     *
     * @return 真的换了上下文才返回 true（调用方据此决定是否还要继续同步工具面）
     */
    public boolean syncLive(ChatCommand cmd, ExecutionPolicy policy) {
        String sessionId = cmd.getSessionId();
        if (sessionId == null || sessionId.isBlank()){ return false; }
        String uid = cmd.getUserId() == null || cmd.getUserId().isBlank() ? "guest" : cmd.getUserId();
        var agent = sessions.agentOf(uid, sessionId);
        // 本进程没有这一会话的实例：没有可刷新的活状态，不算失败（下一轮走开轮路径）。
        if (agent == null){ return true; }
        PermissionContextState expected = AgentxPermissions.contextOf(policy, cmd.getGuestMcpServers(),
                agent.getToolkit(), AgentxTextUtil.canInteract(cmd));
        try {
            var state = agent.getDelegate().getAgentState(uid, sessionId);
            if (state == null){ return false; }
            if (expected.equals(state.getPermissionContext())){ return true; }
            PermissionContextState previous = state.getPermissionContext();
            state.setPermissionContext(expected);
            // 临时补丁：框架活状态里的 permissionContext 改了，但正在裁决的 PermissionEngine 仍是
            // 开轮时缓存的那份。反射把它原地换掉；失败就把 state 回退，交给正常路径下一轮重试。
            if (!AgentxPermissionEngineReflection.swap(agent.getDelegate(), uid, sessionId, expected)) {
                state.setPermissionContext(previous);
                log.warn("[agentx] 活轮权限上下文反射刷新失败，已回退 state session={}", sessionId);
                return false;
            }
            log.info("[agentx] 活轮权限上下文已在内存刷新 session={} policy={}", sessionId,
                    policy == null ? "null" : policy.describe());
            return true;
        } catch (RuntimeException e) {
            log.warn("[agentx] 活轮权限上下文刷新失败 session={} err={}", sessionId, e.toString());
            return false;
        }
    }
}
