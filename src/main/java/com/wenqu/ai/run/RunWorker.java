package com.wenqu.ai.run;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Service;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.mapper.RunMapper;
import com.wenqu.ai.model.Run;
import com.wenqu.ai.model.RunCommand;
import com.wenqu.ai.service.chat.ChatTurnPipeline;
import com.wenqu.ai.thread.ManagedPools;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** Run worker：抢 lease、心跳续期、消费命令并驱动初始/续跑执行。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RunWorker {

    private static final Duration LEASE_TTL = Duration.ofSeconds(30);
    private static final long HEARTBEAT_MS = 10_000L;

    private final RunStateService states;
    private final RunInteractionService interactions;
    private final RunCommandStore commands;
    private final RunMapper runMapper;
    private final RunInitialExecutor initialExecutor;
    private final RunContinuationExecutor continuationExecutor;
    private final ChatTurnPipeline pipeline;
    private final RunChildWakeService childWake;
    private final Set<String> inflight = ConcurrentHashMap.newKeySet();
    private static final ScheduledExecutorService HEARTBEAT =
            ManagedPools.singleScheduled("run-heartbeat", true);

    public boolean submitInitial(String runId, ChatCommand cmd) {
        if (!inflight.add(runId)) {
            return true;
        }
        boolean ok = pipeline.execute(() -> {
            try {
                runInitial(runId, cmd);
            } finally {
                inflight.remove(runId);
            }
        });
        if (!ok) {
            inflight.remove(runId);
        }
        return ok;
    }

    public boolean submitResume(String runId) {
        if (!inflight.add(runId)) {
            return true;
        }
        boolean ok = pipeline.execute(() -> {
            try {
                resumeQueued(runId);
            } finally {
                inflight.remove(runId);
            }
        });
        if (!ok) {
            inflight.remove(runId);
        }
        return ok;
    }

    private String ownerId() {
        return "run-worker-" + UUID.randomUUID();
    }

    private void runInitial(String runId, ChatCommand cmd) {
        RunLease lease = states.claim(runId, ownerId(), LEASE_TTL);
        if (lease == null) {
            return;
        }
        ScheduledFuture<?> hb = startHeartbeat(runId, lease, cmd.getSessionId());
        try {
            initialExecutor.run(runId, lease, cmd);
        } finally {
            hb.cancel(false);
            notifyChildTerminal(runId);
        }
    }

    private void resumeQueued(String runId) {
        RunLease lease = states.claim(runId, ownerId(), LEASE_TTL);
        if (lease == null) {
            return;
        }
        Run run = runMapper.findByRunId(runId);
        String sessionId = run == null ? null : run.getSessionId();
        ScheduledFuture<?> hb = startHeartbeat(runId, lease, sessionId);
        RunCommand command = null;
        try {
            command = commands.lockNextPending(RunStateService.OWNER_RUN, runId);
            if (command == null) {
                states.markFailed(new RunFailureSpec(runId, lease.fencingToken(), "queue_lost",
                        "排队中的运行缺少待消费命令（服务重启或调度丢失）", "run.error",
                        RunEventStore.kv("message", "运行已中断，请重新发起")));
                return;
            }
            if ("stop".equals(command.getKind())) {
                interactions.markStoppedRunning(runId, lease.fencingToken(), "{}");
            } else {
                continuationExecutor.run(runId, lease, command);
            }
        } catch (Exception e) {
            log.error("[RUN] worker 续跑异常 run={}: {}", runId, e.toString(), e);
            states.markFailed(new RunFailureSpec(runId, lease.fencingToken(), "worker_error",
                    "运行处理异常，请重试", "run.error",
                    RunEventStore.kv("message", "运行处理异常，请重试")));
        } finally {
            if (command != null) {
                try {
                    commands.consume(command.getId());
                } catch (RuntimeException e) {
                    log.warn("[RUN] 命令消费标记失败 id={}: {}", command.getId(), e.toString());
                }
            }
            hb.cancel(false);
            notifyChildTerminal(runId);
        }
    }

    private void notifyChildTerminal(String runId) {
        try {
            childWake.onChildTerminal(runId);
        } catch (RuntimeException e) {
            log.warn("[RUN] 子 Run 终态唤醒父 Run 失败 run={}: {}", runId, e.toString());
        }
    }

    private ScheduledFuture<?> startHeartbeat(String runId, RunLease lease, String sessionId) {
        return HEARTBEAT.scheduleAtFixedRate(() -> {
            try {
                if (!states.renew(lease, LEASE_TTL)) {
                    RunExecutionRegistry.ActiveRun active = RunExecutionRegistry.get(sessionId);
                    if (active != null && runId.equals(active.runId())) {
                        active.requestStop();
                    }
                    return;
                }
                Run row = runMapper.findByRunId(runId);
                if (row != null && row.getStopRequestedAt() != null) {
                    RunExecutionRegistry.ActiveRun active = RunExecutionRegistry.get(sessionId);
                    if (active != null && runId.equals(active.runId())) {
                        active.requestStop();
                    }
                }
            } catch (RuntimeException e) {
                log.warn("[RUN] 心跳异常 run={}: {}", runId, e.toString());
            }
        }, HEARTBEAT_MS, HEARTBEAT_MS, TimeUnit.MILLISECONDS);
    }

    /** 当前是否正在本进程处理某个 Run。 */
    public boolean isInflight(String runId) {
        return inflight.contains(runId);
    }

    /** 构造一份用于占位心跳的远端时刻（测试可读）。 */
    public static LocalDateTime now() {
        return LocalDateTime.now();
    }
}
