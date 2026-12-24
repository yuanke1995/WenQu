package com.wenqu.ai.agentx;

import java.util.function.Supplier;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.permission.SandboxMode;
import com.wenqu.ai.service.workspace.EffectiveWorkspace;
import com.wenqu.ai.service.workspace.WorkspaceService;
import com.wenqu.ai.service.sandbox.SandboxService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 本轮框架文件系统的解析（从 AgentscopeChatEngine 抽出）：按工作区类型与沙盒装配状态
 * 决定用「工作区目录 / 会话临时目录 / 沙盒」哪一套。
 *
 * <p>聊天档用宿主会话临时目录（文件工具可用、shell 不注册、不建容器）；工作区档若沙盒没装配成功
 * （超时/失败）也退到同一份临时目录，避免回落到宿主共享目录。隐式会话的本机后端没有 SandboxContext，
 * 用「会话目录是否就绪」来判。
 *
 * @author yuanke
 */
@Slf4j
@RequiredArgsConstructor
public class AgentxFilesystemResolver {

    private final FrameworkSessions sessions;
    private final SandboxService sandboxService;
    private final WorkspaceService projectService;
    private final AgentxPromptContext promptCtx;

    public io.agentscope.harness.agent.filesystem.AbstractFilesystem resolve(
            ChatCommand cmd, boolean unrestrictedWrites, boolean sandboxEnabled,
            EffectiveWorkspace ew) {
        if (sandboxService == null){ return null; }
        String uid = cmd.getUserId();
        String sessionId = cmd.getSessionId();
        if (uid == null || uid.isBlank() || sessionId == null || sessionId.isBlank()){ return null; }
        String memoryAgentId = promptCtx.memoryAgentIdOf(cmd);
        FsContext ctx = new FsContext(cmd, liveUnrestricted(cmd, unrestrictedWrites), sandboxEnabled,
                sessionId, uid, memoryAgentId);
        return ew != null ? byWorkspace(ctx, ew) : byState(ctx);
    }

    /**
     * 「越界写放不放开」按调用现取本轮策略，而不是把建实例那轮的布尔值烤进文件系统。
     * <p>用户中途把档位切到完全权限/切回来，下一次文件写入就要跟着变；文件系统按方案常驻跨轮，
     * 所以这里给的是供给方而非值。轮间空档（没有活轮）回落建实例时那份。
     */
    private Supplier<Boolean> liveUnrestricted(ChatCommand cmd, boolean fallback) {
        return () -> {
            AgentxTurnSlot.Turn turn = sessions.turnSlot(cmd).current();
            if (turn == null || turn.policy() == null) {
                return fallback;
            }
            return turn.policy().sandboxMode() == SandboxMode.DANGER_FULL_ACCESS;
        };
    }

    /** 文件系统解析上下文：命令/写入与会话归属（byWorkspace 与 byState 共用）。 */
    private record FsContext(ChatCommand cmd, Supplier<Boolean> unrestrictedWrites, boolean sandboxEnabled,
                             String sessionId, String uid, String memoryAgentId) {
    }

    /** 建实例那轮已经解析过工作区：按 EW 的 kind 与沙盒装配状态直接定。 */
    private io.agentscope.harness.agent.filesystem.AbstractFilesystem byWorkspace(
            FsContext ctx, EffectiveWorkspace ew) {
        ChatCommand cmd = ctx.cmd();
        Supplier<Boolean> unrestrictedWrites = ctx.unrestrictedWrites();
        boolean sandboxEnabled = ctx.sandboxEnabled();
        String sessionId = ctx.sessionId();
        String uid = ctx.uid();
        String memoryAgentId = ctx.memoryAgentId();
        if (!sandboxEnabled || ew.kind() == EffectiveWorkspace.Kind.CHAT_SCRATCH) {
            return sandboxService.chatScratchFilesystem(sessionId, uid, memoryAgentId);
        }
        boolean attached = sessions.sandboxAttached(sessions.key(cmd));
        if (ew.kind() == EffectiveWorkspace.Kind.IMPLICIT_CLOUD && !attached) {
            return sandboxService.chatScratchFilesystem(sessionId, uid, memoryAgentId);
        }
        return sandboxService.frameworkFilesystem(ew, unrestrictedWrites, attached, memoryAgentId);
    }

    /**
     * 运行期现查（没有 EW）：聊天档用宿主会话临时目录；工作区档若沙盒没装配成功也退到同一份，
     * 避免回落到宿主共享目录。隐式会话的本机后端没有 SandboxContext，用「会话目录是否就绪」来判。
     */
    private io.agentscope.harness.agent.filesystem.AbstractFilesystem byState(FsContext ctx) {
        ChatCommand cmd = ctx.cmd();
        Supplier<Boolean> unrestrictedWrites = ctx.unrestrictedWrites();
        boolean sandboxEnabled = ctx.sandboxEnabled();
        String sessionId = ctx.sessionId();
        String uid = ctx.uid();
        String memoryAgentId = ctx.memoryAgentId();
        boolean localWorkspace = isLocalWorkspace(sessionId);
        boolean localSession = sandboxEnabled && !localWorkspace && hasLocalSession(sessionId, uid);
        boolean attached = sessions.sandboxAttached(sessions.key(cmd));
        if (!sandboxEnabled || (!localWorkspace && !localSession && !attached)) {
            return sandboxService.chatScratchFilesystem(sessionId, uid, memoryAgentId);
        }
        return sandboxService.frameworkFilesystem(sessionId, uid, unrestrictedWrites, attached, memoryAgentId);
    }

    /** 直连工作区（文件就在用户电脑上）。 */
    private boolean isLocalWorkspace(String sessionId) {
        try {
            com.wenqu.ai.model.Workspace p = projectService.projectOfSession(sessionId);
            return p != null && projectService.isDirect(p);
        } catch (RuntimeException e) {
            log.debug("[PROFILE] 工作区类型解析失败，按沙盒状态判文件系统 session={}: {}",
                    sessionId, e.toString());
            return false;
        }
    }

    /** 本机会话目录是否就绪（隐式会话的本机后端没有 SandboxContext）。 */
    private boolean hasLocalSession(String sessionId, String uid) {
        try {
            return sandboxService.localSessionWorkspace(sessionId, uid);
        } catch (RuntimeException e) {
            log.warn("[PROFILE] 本机会话目录解析失败，本轮按沙盒状态判文件系统 session={}: {}",
                    sessionId, e.toString());
            return false;
        }
    }
}
