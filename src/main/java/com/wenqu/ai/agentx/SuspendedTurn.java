package com.wenqu.ai.agentx;

import com.wenqu.ai.service.model.ModelRegistryService;
import io.agentscope.harness.agent.session.AgentSession;

/**
 * 一轮因人在回路待办而挂起时留在内存里的续跑上下文。
 * <p>跟随循环在待办处退出、归还 {@code chat-pipeline} 线程；这里保住录制器、游标、待办去重集合、
 * 原通道与任务句柄——等价于 DSH 里 {@code await} 挂起的异步续体，只是 Java 侧用「退出-重入」表达。
 * <p>进程重启或条目被淘汰后这份上下文就没了，答复会走既有的冷路径（从 Redis stateStore 重建会话续跑）。
 * 挂起条目是<b>有预算的内存缓存</b>：超出配额/空闲/断线即卸载，卡片仍保持 PENDING，等待时间不受限。
 */
public final class SuspendedTurn {

    /** 单条上下文的固定开销估值：AgentSession 壳、任务句柄与闭包对象。 */
    private static final long BASE_ESTIMATED_BYTES = 128L * 1024;
    /** 每个 Java char 的粗估堆占（UTF-16 + 对象头留量）。 */
    private static final long BYTES_PER_CHAR = 2L;

    final String sessionKey;
    final AgentxFollowCtx ctx;
    final ModelRegistryService.ModelRoute route;
    final String userMessageId;
    final AgentSession.Task task;
    /** 挂起时刻：只作内存缓存空闲卸载判据，不写任何业务超时状态。 */
    long suspendedAt = System.currentTimeMillis();

    SuspendedTurn(String sessionKey, AgentxFollowCtx ctx, ModelRegistryService.ModelRoute route,
                  String userMessageId, AgentSession.Task task) {
        this.sessionKey = sessionKey;
        this.ctx = ctx;
        this.route = route;
        this.userMessageId = userMessageId;
        this.task = task;
    }

    public String sessionKey() {
        return sessionKey;
    }

    public String sessionId() {
        return ctx.cmd.getSessionId();
    }

    public String turnId() {
        return ctx.turnId;
    }

    /** 配额归属键：优先本轮真实归属（游客用访客 uid，避免所有游客共用 guest 配额）；退回 sessionKey 前缀。 */
    String ownerKey() {
        if (ctx != null && ctx.cmd != null) {
            String uid = ctx.cmd.isGuestMode() ? ctx.cmd.getGuestUid() : ctx.cmd.getUserId();
            if (uid != null && !uid.isBlank()) {
                return (ctx.cmd.isGuestMode() ? "guest:" : "") + uid;
            }
        }
        int split = sessionKey == null ? -1 : sessionKey.indexOf('|');
        return split > 0 ? sessionKey.substring(0, split) : String.valueOf(sessionKey);
    }

    /** 估算这条挂起上下文占用的堆字节数（粗粒度预算用，不追求精确）。 */
    long estimatedBytes() {
        long chars = ctx == null || ctx.recording == null ? 0L : ctx.recording.estimatedChars();
        return BASE_ESTIMATED_BYTES + chars * BYTES_PER_CHAR;
    }
}
