package com.wenqu.ai.agentx;

import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.subagent.SubAgentBranchRuntime;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.sandbox.SandboxService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.session.SessionExportSink;
import io.agentscope.harness.agent.sandbox.SandboxContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 建实例时的 RuntimeContext 装配：身份、强制同步、沙盒上下文、落点槽位与事件归档出口。
 */
@Slf4j
@RequiredArgsConstructor
class FrameworkSessionContextBuilder {

    private final ConfigService configService;
    private final SandboxService sandboxService;
    private final SessionLogArchive archive;
    private final FrameworkSessionStore store;

    RuntimeContext buildContext(ChatCommand cmd, String key, boolean attachSandbox) {
        String ctxUid = cmd.getUserId() == null || cmd.getUserId().isBlank()
                ? "guest" : cmd.getUserId();
        RuntimeContext.Builder ctxBuilder = RuntimeContext.builder()
                .userId(ctxUid)
                .sessionId(cmd.getSessionId());
        applyForceSync(cmd, ctxBuilder);
        boolean sandboxOk = attachSandboxContext(cmd, ctxBuilder, attachSandbox);
        store.sandboxAttached.put(key, sandboxOk);
        // 本轮落点槽位必须进 RuntimeContext：重建实例时 buildAgent 里的工具闭包要捕获它，
        // 而工具调用发生在框架的弹性线程上，只有 ctx 里的这一份能保证「同一个会话同一个槽位」。
        ctxBuilder.put(AgentxTurnSlot.class, store.turnSlot(key));
        // 事件日志归档（框架的导出 outbox）：sink 挂在 RuntimeContext 上，框架建 SessionRecorder 时
        // 从这一份取（ReActAgent 认 SessionExportSink.CONTEXT_KEY），此后每轮心跳按持久游标增量送。
        // 按会话各挂一个 sink：事件本身不带会话号，写哪个文件只能由 sink 自己带着归属。
        if (archive != null && archive.enabled()) {
            ctxBuilder.put(SessionExportSink.CONTEXT_KEY,
                    archive.sinkFor(ctxUid, cmd.getSessionId()));
        }
        return ctxBuilder.build();
    }

    private void applyForceSync(ChatCommand cmd, RuntimeContext.Builder ctxBuilder) {
        // 子助手强制同步等待：父轮要等到人的审批答复，而不是模型填的 30s 就转异步、结果没人接。
        // 超时时框架会调 WenquConsultSubagent.interrupt()，那一支会被真正 stopTurn 收口。
        if (ConfigDefaults.AGENT_SPAWN_FORCE_SYNC) {
            int syncSeconds = SubAgentBranchRuntime.spawnSyncTimeoutSeconds(configService);
            ctxBuilder.put("agentscope.subagent.force_sync", Boolean.TRUE);
            ctxBuilder.put("agentscope.subagent.force_sync_timeout_seconds", syncSeconds);
            log.info("[agentx] 子助手强制同步等待：{}s（session={}；超时后由 interrupt 真停分支）",
                    syncSeconds, cmd.getSessionId());
        }
    }

    private boolean attachSandboxContext(ChatCommand cmd, RuntimeContext.Builder ctxBuilder,
                                         boolean attachSandbox) {
        // 沙盒上下文：挂上后框架的文件工具与 ShellExecuteTool 才有沙箱可用。
        // 取不到时返回 null（沙盒不可用 / 无会话），此时本轮不挂框架沙箱，
        // 模型退回无沙箱工具，而不是整轮失败。
        boolean sandboxOk = false;
        if (!attachSandbox || sandboxService == null) {
            return false;
        }
        String uid = cmd.getUserId();
        String sessionId = cmd.getSessionId();
        if (uid == null || uid.isBlank() || sessionId == null || sessionId.isBlank()) {
            return false;
        }
        try {
            // 有界装配：只等 10 秒。沙盒装配（建容器）挂在开轮路径上，基础设施一慢
            // 整轮就一个字节都出不来；超时本轮退回无沙盒形态，
            // 装配继续在后台跑完、下一轮命中。
            SandboxContext sandboxCtx =
                    sandboxService.frameworkSandboxContextBounded(sessionId, uid,
                            /* unrestrictedWrites */ false);
            if (sandboxCtx != null) {
                sandboxOk = true;
                // 只挂 SandboxContext：文件系统由 build 期的 .abstractFilesystem(...) 那一份负责。
                // 框架的 FilesystemTool / ShellExecuteTool 在 build 期就绑好了文件系统，
                // 往这里再塞一份 AbstractFilesystem 只会多出一个「与内部消费者不同源」的第二实例
                // （同一个容器、两份对象）；框架自己在 ensureSessionDefaults 里会把 build 期那份
                // （workspaceManager.getFilesystem()）补进 ctx 供 sessionLog 等内部消费者用。
                // 缺 SandboxContext 才是真缺：没有 defaultSandboxContext（问渠不走声明式 spec 路线），
                // 框架解析不到沙箱。
                ctxBuilder.put(SandboxContext.class, sandboxCtx);
            }
        } catch (RuntimeException e) {
            log.warn("[agentx] 框架沙箱上下文注入失败（session={}）：{}", sessionId, e.toString());
        }
        return sandboxOk;
    }
}
