package com.wenqu.ai.service.sandbox;

import com.wenqu.ai.model.Workspace;
import com.wenqu.ai.sandbox.ProvisionerSandbox;
import com.wenqu.ai.sandbox.ProvisionerSandboxBackend;
import com.wenqu.ai.sandbox.ProvisionerSandboxClient;
import com.wenqu.ai.sandbox.ProvisionerSandboxProvider;
import com.wenqu.ai.sandbox.ProvisionerSandboxState;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.workspace.WorkspaceService;
import io.agentscope.harness.agent.sandbox.SandboxContext;
import lombok.extern.slf4j.Slf4j;

/**
 * 框架侧 SandboxContext 装配与每用户租约控制。
 */
@Slf4j
class SandboxContextFactory {

    private final ProvisionerSandboxProvider provider;
    private final WorkspaceService projectService;
    private final ConfigService configService;
    private final SandboxWorkspaceResolver resolver;

    SandboxContextFactory(ProvisionerSandboxProvider provider, WorkspaceService projectService,
                          ConfigService configService, SandboxWorkspaceResolver resolver) {
        this.provider = provider;
        this.projectService = projectService;
        this.configService = configService;
        this.resolver = resolver;
    }

    /** 每用户沙盒租约：超过 sandbox.maxPerUser 时循环回收该用户最久未用的连接，给当前作用域腾位。 */
    void ensureUserLease(String uid, String currentScope) {
        int max = configService.getInt("sandbox.maxPerUser", 0);
        if (max <= 0) {
            return;
        }
        int count = provider.connectionsOf(uid).size();
        if (count < max) {
            return;
        }
        int evicted = 0;
        while (count >= max && provider.evictOldestForUser(uid, currentScope)) {
            count--;
            evicted++;
        }
        if (evicted > 0) {
            log.info("[SANDBOX] 用户 {} 沙盒租约达上限 {}，回收 {} 个最久未用连接",
                    uid, max, evicted);
        }
    }

    /**
     * 产框架侧的 {@link SandboxContext}。
     *
     * <p>按官网「自管沙箱实例（高级）」的 {@code externalSandbox} 模式：沙箱由问渠创建与持有，
     * 框架只在本次 call 期间借用，call 结束只 {@code stop()} 不 {@code shutdown()}。
     *
     * <p><b>作用域口径与 {@link SandboxBackendFactory#backend} 完全同源</b>——都走 {@code scopeOf}，
     * 所以框架工具与自研工具看到的是同一个容器、同一份工作区文件。
     * 这是本方法存在的意义：scope 解析只应有一处真源，否则两套沙箱会各算各的。
     *
     * @param sessionId 会话 id（决定工作区/会话级作用域）
     * @param uid       归属用户（决定沙箱 id 与持久卷子路径）
     * @return 可直接 {@code RuntimeContext.put(SandboxContext.class, ctx)} 的上下文；不可用时返回 null
     */
    SandboxContext frameworkSandboxContext(String sessionId, String uid, boolean unrestrictedWrites) {
        if (sessionId == null || sessionId.isBlank() || uid == null || uid.isBlank()) {
            return null;
        }
        try {
            // 隐式会话的本机后端：文件与命令走执行器，不建服务器容器。
            var sessionWs = resolver.resolveSessionWorkspace(sessionId, uid);
            if (sessionWs != null && sessionWs.local()) {
                return null;
            }
            // 显式工作区走本机执行器（或尚未绑目录），不需要服务器沙盒；直接返回 null，
            // FrameworkSessions 的 sandboxAttached 会置 false。
            Workspace bound = projectService.projectOfSession(sessionId);
            if (bound != null && !Workspace.PURPOSE_CONVERSATION.equals(bound.getPurpose())) {
                return null;
            }
            var scope = resolver.scopeOf(sessionId, uid);
            // 每用户租约上限：当前作用域还没有连接才核算，已有连接直接复用，不能因为一句普通轮
            // 把用户另一个正在用的沙盒顶掉。超出上限按 LRU 回收最久未用的那条（文件在宿主卷上不丢）。
            if (!provider.isConnected(scope.scopeId(), uid)) {
                ensureUserLease(uid, scope.scopeId());
            }
            ProvisionerSandboxBackend backend = new ProvisionerSandboxBackend(
                    provider, scope.scopeId(), uid, scope.workdirPath(),
                    true, true, unrestrictedWrites, ProvisionerSandboxBackend.procTagFor(sessionId));
            ProvisionerSandboxState state = new ProvisionerSandboxState();
            state.setThreadId(scope.scopeId());
            state.setUid(uid);
            state.setWorkdirPath(scope.workdirPath());
            state.setSandboxId(ProvisionerSandboxProvider.sandboxIdForThread(scope.scopeId(), uid));
            state.setSessionId(state.getSandboxId());
            state.setWorkspaceRootReady(true);

            ProvisionerSandbox sandbox = new ProvisionerSandbox(backend, state);
            sandbox.start();
            return SandboxContext.builder()
                    .client(new ProvisionerSandboxClient(provider))
                    .externalSandbox(sandbox)
                    .build();
        } catch (Exception e) {
            // 沙盒不可用不该让整轮问答失败：问渠侧的沙盒工具也会返回失败文本让模型自行调整。
            // 这里只不提供框架沙箱上下文，模型退回无沙盒工具的形态。
            log.warn("[SANDBOX] 框架沙箱上下文装配失败，本轮不挂框架沙箱 (session={}): {}",
                    sessionId, e.getMessage());
            return null;
        }
    }
}
