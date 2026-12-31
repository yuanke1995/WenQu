package com.wenqu.ai.agent.subagent;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.hitl.HitlCardStore;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.run.RunChildWakeService;
import com.wenqu.ai.run.RunLiveControl;
import com.wenqu.ai.service.chat.CollectingSseEmitter;
import com.wenqu.ai.service.config.ConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 子智能体分支的单支运行编排：启动子 Run、帧采集、超时收口、回报组装与落账。
 * <p>全异步：子轮以 Run 执行，收尾由 {@link CollectingSseEmitter#onSettled} 回调推进，
 * 不保留同步等待线程池，也不阻塞任何线程等待子轮或人工裁决。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SubAgentBranchExecutor {

    private final ConfigService configService;
    private final RunLiveControl runtime;
    private final HitlCardStore hitlCards;
    private final SubAgentBranchRegistry registry;
    private final SubAgentBranchLedger ledger;
    private final SubAgentBranchResultSupport resultSupport;
    private final SubAgentBranchLiveBridge liveBridge;
    private final RunChildWakeService childWake;

    BranchRunner create(SubAgentBranchRuntime.BranchSpec params) {
        return new BranchRunner() {
            @Override
            public BranchReport run(BranchRequest req) {
                throw new UnsupportedOperationException("子智能体分支已改为异步 Run 执行，不支持同步等待");
            }

            @Override
            public CompletableFuture<BranchReport> runAsync(BranchRequest req) {
                return new BranchRun(req, params).start();
            }
        };
    }

    /** 完成回报构建所需的请求、父轮上下文与子会话身份。 */
    private record DoneContext(BranchRequest req, SubAgentBranchRuntime.BranchSpec spec, String childSession) {
    }

    /**
     * 子助手强制同步等待秒数：框架 ctx（{@code FrameworkSessions}）与分支自身收口共用这一份。
     */
    public static int spawnSyncTimeoutSeconds(ConfigService configService) {
        int configured = ConfigDefaults.AGENT_SPAWN_SYNC_TIMEOUT_SECONDS;
        if (configured > 0){ return Math.min(600, Math.max(30, configured)); }
        long budget = (long) ConfigDefaults.AGENT_CONSULT_TIMEOUT_MS;
        return (int) Math.min(600L, Math.max(60L, budget / 1000L + 60L));
    }

    /** 单支异步运行的上下文与收口状态。 */
    private final class BranchRun {
        private final BranchRequest req;
        private final SubAgentBranchRuntime.BranchSpec p;
        private final long start = System.currentTimeMillis();
        private final CollectingSseEmitter sink = new CollectingSseEmitter();
        private final SubAgentBranchCapture capture;
        private final CompletableFuture<BranchReport> future = new CompletableFuture<>();
        private final AtomicBoolean finished = new AtomicBoolean(false);
        private String childSession;
        private Runnable liveCloser;
        private boolean registered;

        BranchRun(BranchRequest req, SubAgentBranchRuntime.BranchSpec p) {
            this.req = req;
            this.p = p;
            int branchIndex = Math.max(0, req.branchIndex());
            this.capture = new SubAgentBranchCapture(runtime, req, sink, p.parentEmitter(),
                    p.parentSessionId(), branchIndex);
        }

        CompletableFuture<BranchReport> start() {
            capture.attach();
            try {
                childSession = registry.childSessionFor(req);
                if (req.conversation() != null){ req.conversation().childSessionId(childSession); }
                liveBridge.initTeam(req, childSession);
                registry.register(p.parentSessionId(), childSession, req.userId(), sink);
                registered = true;
                liveCloser = liveBridge.startLive(childSession, sink, p.intoText());
                p.turn().run(buildCommand(req, childSession, p), sink);
                sink.onSettled(this::onSettled);
                scheduleTimeout();
            } catch (Exception e) {
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                log.warn("[SUBAGENT] 全循环分支启动异常（按失败降级，不影响主链路）{}: {}",
                        req.describe(), cause.toString());
                finish(BranchReport.failed(BranchReport.FAILED, cause.toString(),
                        System.currentTimeMillis() - start, capture.workSteps()));
            }
            return future;
        }

        private void scheduleTimeout() {
            long forceSyncMs = ConfigDefaults.AGENT_SPAWN_FORCE_SYNC
                    ? spawnSyncTimeoutSeconds(configService) * 1000L : 0L;
            long delay = req.timeoutMs();
            if (forceSyncMs > 0) {
                delay = Math.min(delay, Math.max(1_000L, forceSyncMs - 5_000L));
            }
            CompletableFuture.runAsync(this::onTimeout,
                    CompletableFuture.delayedExecutor(Math.max(1_000L, delay), TimeUnit.MILLISECONDS));
        }

        private void onTimeout() {
            if (finished.get()) {
                return;
            }
            if (stillWaitingHuman(childSession, req.userId())) {
                log.info("[SUBAGENT] 子轮在等人工裁决，不限时等待: session={}", childSession);
                return;
            }
            runtime.stopTurn(childSession, req.userId());
            finish(BranchReport.failed(BranchReport.TIMEOUT,
                    "分支超时（" + req.timeoutMs() / 1000 + " 秒）", System.currentTimeMillis() - start,
                    capture.workSteps()));
        }

        private void onSettled() {
            if (finished.get()) {
                return;
            }
            if (sink.lastError() != null && !sink.lastError().isBlank()) {
                finish(BranchReport.failed(BranchReport.FAILED, sink.lastError(),
                        System.currentTimeMillis() - start, capture.workSteps()));
                return;
            }
            String answer = sink.answer() == null ? "" : sink.answer().strip();
            if (answer.isBlank()) {
                finish(BranchReport.failed(BranchReport.FAILED, "子智能体未产生回答",
                        System.currentTimeMillis() - start, capture.workSteps()));
                return;
            }
            finish(buildDoneReport(new DoneContext(req, p, childSession), sink, capture, start));
        }

        private void finish(BranchReport rep) {
            if (!finished.compareAndSet(false, true)) {
                return;
            }
            try {
                ledger.writeRunLedger(req, rep, capture.runFrames());
            } catch (RuntimeException e) {
                log.warn("[SUBAGENT] 分支账本落库失败（不影响回报）{}: {}", req.describe(), e.toString());
            }
            cleanupBeforeComplete();
            future.complete(rep);
            // 子分支收尾：若父轮因「子在等人工」而挂起，完成父任务后唤醒它继续跟到收尾
            childWake.childFinished(childSession, p.parentSessionId());
        }

        private void cleanupBeforeComplete() {
            if (registered){ registry.unregister(p.parentSessionId(), childSession); }
            if (liveCloser != null) {
                try { liveCloser.run(); } catch (RuntimeException ignored) { /* 订阅已摘 */ }
            }
            if (childSession != null) {
                registry.markPendingTerminal(req.userId(), childSession);
            }
            RunLiveControl.forgetSseChannel(sink);
            if (childSession != null && req.teamMode()) {
                liveBridge.finishTeam(req, childSession);
            }
        }
    }

    private ChatCommand buildCommand(BranchRequest req, String childSession, SubAgentBranchRuntime.BranchSpec p) {
        return ChatCommand.builder()
                .sessionId(childSession)
                .question(req.question())
                .userId(req.userId())
                .userImages(List.of())
                .attachments(List.of())
                .skills(List.of())
                .agentId(req.childAgentId())
                .modelOverride(req.modelRef())
                .guestMode(p.guestMode())
                .apiKey(p.apiKey())
                .subagentDepth(req.depth())
                .parentBrief(req.parentBrief())
                .parentSessionId(req.parentSessionId())
                .parentTurnId(p.parentTurnId())
                .rootSessionId(registry.rootFor(req))
                .parentScopeKbIds(req.parentScopeKbIds() == null
                        ? null : List.copyOf(req.parentScopeKbIds()))
                .inheritedApprovalMode(p.inheritedApprovalMode())
                .source(p.source())
                .teamMode(req.teamMode())
                .memberSessionId(req.teamMode() ? childSession : null)
                .memberName(req.memberName())
                .teamRootSessionId(req.teamMode()
                        ? (req.teamRootSessionId() == null ? req.parentSessionId() : req.teamRootSessionId())
                        : null)
                .build();
    }

    /** 子轮是否正挂在人工裁决上（未裁决的卡或挂起中的轮）。 */
    private boolean stillWaitingHuman(String childSession, String userId) {
        if (hitlCards.hasPendingForSession(childSession)) {
            return true;
        }
        String key = (userId == null || userId.isBlank() ? "guest" : userId) + "|" + childSession;
        return com.wenqu.ai.run.RunExecutionRegistry.has(key);
    }

    private BranchReport buildDoneReport(DoneContext done, CollectingSseEmitter sink,
                                         SubAgentBranchCapture capture, long start) {
        BranchRequest req = done.req();
        String answer = sink.answer() == null ? "" : sink.answer().strip();
        var parsed = resultSupport.parseDone(sink.donePayload(), capture.workSteps());
        var artifacts = resultSupport.adoptArtifacts(done.childSession(), done.spec().parentSessionId());
        long ms = System.currentTimeMillis() - start;
        log.info("[SUBAGENT] 全循环分支完成 {}：正文 {}字 引用 {} 条 工具步 {} 产物 {} 个 耗时 {}ms",
                req.describe(), answer.length(), parsed.childSources().size(), parsed.steps(),
                artifacts.files().size(), ms);
        return new BranchReport(BranchReport.DONE, answer, List.copyOf(parsed.childSources()),
                List.copyOf(parsed.childImages()), parsed.steps(), List.copyOf(capture.workSteps()),
                List.copyOf(artifacts.files()), List.copyOf(artifacts.details()), ms, null);
    }
}
