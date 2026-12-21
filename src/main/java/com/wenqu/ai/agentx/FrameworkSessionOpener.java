package com.wenqu.ai.agentx;

import com.wenqu.ai.agent.chat.ChatCommand;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.session.AgentSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.function.Function;

/**
 * 打开/重建框架会话实例：按会话分片串行、模型与绑定键变化时接管同一会话。
 */
@Slf4j
@RequiredArgsConstructor
class FrameworkSessionOpener {

    /**
     * open 的按会话分片串行锁（固定 64 片）：open 本体是 check-then-act（held.get → 建实例 → held.put）。
     * 用户问答轮有轮级互斥挡着，但目标续跑/接回待办/答完补跟随三条旁路不经过它——两路同时 open 同一个
     * (uid, sessionId) 会各建一个 HarnessAgent 且都 session.start()，后写者覆盖 held，前一个泄漏且握着
     * 会话写租约（后续轮撞 "Session already has an active writer"）。冷启动建实例可达数十秒，同一会话的
     * 并发 open 本就该串行等；不同会话落在不同分片，互不牵连。固定分片免掉锁表清理与竞争移除麻烦。
     */
    private static final Object[] OPEN_LOCKS = new Object[64];

    static {
        for (int i = 0; i < OPEN_LOCKS.length; i++) {
            OPEN_LOCKS[i] = new Object();
        }
    }

    private final FrameworkSessionStore store;
    private final TransientSessionState transientState;
    private final AgentxCluster cluster;
    private final FrameworkSessionLifecycle lifecycle;
    private final FrameworkSessionContextBuilder contextBuilder;

    public AgentSession open(ChatCommand cmd, String modelRef, String bindingKey,
                             Function<RuntimeContext, HarnessAgent> agentFactory) {
        return open(cmd, modelRef, bindingKey, agentFactory, true);
    }

    /**
     * @param attachSandbox false = 本轮是聊天档：不装配沙盒容器，直接建实例；
     *                      文件系统由调用方换成宿主临时目录（见 {@code SandboxService#chatScratchFilesystem}）。
     */
    public AgentSession open(ChatCommand cmd, String modelRef, String bindingKey,
                             Function<RuntimeContext, HarnessAgent> agentFactory,
                             boolean attachSandbox) {
        String key = FrameworkSessionStore.key(cmd);
        synchronized (OPEN_LOCKS[Math.floorMod(key.hashCode(), OPEN_LOCKS.length)]) {
            return openLocked(new OpenSpec(cmd, modelRef, bindingKey, agentFactory, key, attachSandbox));
        }
    }

    /** 实例开启请求包：open 的全部参数 + 预算的会话键（openLocked 在锁内复用）。 */
    private record OpenSpec(ChatCommand cmd, String modelRef, String bindingKey,
                            Function<RuntimeContext, HarnessAgent> agentFactory, String key,
                            boolean attachSandbox) {
    }

    private AgentSession openLocked(OpenSpec spec) {
        String wantBinding = spec.bindingKey() == null ? "" : spec.bindingKey();
        FrameworkSessions.Held current = store.held.get(spec.key());
        // /compact 强制压缩那一实例的 triggerMessages(1) 只应作用一轮：下次开轮丢掉它、用默认配置重建。
        // 两个标记都要取走（用 | 而不是 ||，否则第二个 remove 被短路、标记永久留着）。
        boolean stale = transientState.consumeRebuildAfterCompact(spec.key())
                | store.staleConfigKeys.remove(spec.key());
        if (stale && current != null) {
            lifecycle.closeQuietly(spec.key(), current);
            store.held.remove(spec.key());
            current = null;
        }
        if (current != null && current.modelRef().equals(spec.modelRef())
                && current.bindingKey().equals(wantBinding)) {
            lifecycle.touch(spec.key());
            return current.session();
        }
        discardCurrent(spec, current, wantBinding);
        RuntimeContext ctx = contextBuilder.buildContext(spec.cmd(), spec.key(), spec.attachSandbox());
        HarnessAgent agent = spec.agentFactory().apply(ctx);
        AgentSession session = agent.session(ctx);
        session.start();
        store.held.put(spec.key(), new FrameworkSessions.Held(agent, session, spec.modelRef(), wantBinding));
        cluster.claimHeld(spec.key());   // 实例归本副本：别的副本据此把人在回路的答复转投过来，而不是本地重建第二个
        lifecycle.touch(spec.key());
        lifecycle.evictOverflow();
        return session;
    }

    private void discardCurrent(OpenSpec spec, FrameworkSessions.Held current, String wantBinding) {
        if (current == null) {
            return;
        }
        // 旧实例不再能用：模型、人设、工具表、技能范围都只能在 build 期定。关掉并接管同一条会话
        // ——会话状态在 stateStore 里，重建不丢历史（与换模型同一套依据）。
        boolean modelChanged = !current.modelRef().equals(spec.modelRef());
        lifecycle.closeQuietly(spec.key(), current);
        store.held.remove(spec.key());
        if (modelChanged) {
            log.info("[agentx] 会话 {} 模型切换 {}→{}，重建实例并接管同一会话",
                    spec.key(), current.modelRef(), spec.modelRef());
        } else {
            // spec.bindingKey() 现在含本机绝对路径（显式工作区的 root、隐式会话的 wsRoot），不落日志原文：
            // 只打短哈希供「这次是不是同一份键」排障，完整串仅内存比较。
            log.info("[agentx] 会话 {} 智能体换绑/改配置（binding {}→{}），重建实例并接管同一会话",
                    spec.key(), FrameworkKeys.bindingFingerprint(current.bindingKey()),
                    FrameworkKeys.bindingFingerprint(wantBinding));
        }
    }
}
