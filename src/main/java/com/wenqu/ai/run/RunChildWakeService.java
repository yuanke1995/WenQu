package com.wenqu.ai.run;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.mapper.RunMapper;
import com.wenqu.ai.model.Run;
import com.wenqu.ai.model.RunCommand;
import com.wenqu.ai.thread.ManagedPools;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 子 Run 收尾后唤醒因等待子智能体而 WAITING_HUMAN 的父 Run（命令 + 调度唤醒，不占线程）。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RunChildWakeService {

    public static final String KIND_CHILD_RESUME = "child_resume";

    private final RunMapper runMapper;
    private final RunStateService states;
    private final RunCommandStore commands;
    private final ObjectProvider<RunScheduler> scheduler;
    private ScheduledExecutorService retryPool;

    @PostConstruct
    void init() {
        retryPool = ManagedPools.singleScheduled("run-child-wake", true);
    }

    /** 子分支收尾：清理子待办信号，并尝试把挂起的父 Run 放回队列。 */
    public void childFinished(String childSessionId, String parentSessionId) {
        RunExecutionRegistry.childFinished(childSessionId);
        if (parentSessionId == null || parentSessionId.isBlank()) {
            return;
        }
        Run parent = runMapper.findActiveBySession(parentSessionId);
        if (parent == null || !RunStatus.WAITING_HUMAN.name().equals(parent.getStatus())
                || !"child".equals(parent.getWaitingKind())) {
            return;
        }
        if (!wakeParent(parent.getRunId(), childSessionId)) {
            scheduleRetry(parent.getRunId(), childSessionId, 1);
        }
    }

    /** 子轮在父轮完成挂起落库前收尾的竞态：短延后重试几次，仍不是 WAITING_HUMAN 则放弃。 */
    private void scheduleRetry(String runId, String childSessionId, int attempt) {
        if (retryPool == null || attempt > 3) {
            return;
        }
        retryPool.schedule(() -> {
            Run run = runMapper.findByRunId(runId);
            if (run != null && RunStatus.WAITING_HUMAN.name().equals(run.getStatus())
                    && "child".equals(run.getWaitingKind())) {
                if (!wakeParent(runId, childSessionId)) {
                    scheduleRetry(runId, childSessionId, attempt + 1);
                }
            }
        }, 300L * attempt, TimeUnit.MILLISECONDS);
    }

    /** 父 Run 刚标记 WAITING_HUMAN 时竞态兜底：若子待办已消失则立即放回队列。 */
    public void resumeIfChildGone(String runId, String parentSessionId) {
        if (parentSessionId == null || !RunExecutionRegistry.hasChildPending(parentSessionId)) {
            wakeParent(runId, null);
        }
    }

    /** 子 Run 终态（含进程重启后的冷续跑）：按持久化 parent_run_id 且无活跃子 Run 时唤醒父 Run。 */
    public void onChildTerminal(String childRunId) {
        Run child = childRunId == null ? null : runMapper.findByRunId(childRunId);
        if (child == null || !RunStatus.isTerminal(child.getStatus())
                || child.getParentRunId() == null || child.getParentRunId().isBlank()) {
            return;
        }
        RunExecutionRegistry.childFinished(child.getSessionId());
        String parentRunId = child.getParentRunId();
        if (runMapper.findActiveChildRunId(parentRunId) != null) {
            return;
        }
        Run parent = runMapper.findByRunId(parentRunId);
        if (parent == null) {
            return;
        }
        if (RunStatus.WAITING_HUMAN.name().equals(parent.getStatus())
                && "child".equals(parent.getWaitingKind())) {
            if (!wakeParent(parentRunId, child.getSessionId(), childRunId)) {
                scheduleRetry(parentRunId, child.getSessionId(), 1);
            }
        }
    }

    /** 调度扫描：父 Run 仍 WAITING_HUMAN(child) 且子 Run 已全部终态（重启/漏唤醒）时补写 child_resume。 */
    public void recoverWaitingChildParents() {
        List<Run> parents = runMapper.findWaitingChildParents(50);
        for (Run parent : parents) {
            try {
                if (runMapper.countChildren(parent.getRunId()) == 0
                        || runMapper.findActiveChildRunId(parent.getRunId()) != null) {
                    continue;
                }
                wakeParent(parent.getRunId(), parent.getWaitingRef(), null);
            } catch (RuntimeException e) {
                log.warn("[RUN] 子唤醒扫描失败 parent={}: {}", parent.getRunId(), e.toString());
            }
        }
    }

    @Transactional
    public boolean wakeParent(String runId, String childSessionId) {
        return wakeParent(runId, childSessionId, null);
    }

    @Transactional
    public boolean wakeParent(String runId, String childSessionId, String childRunId) {
        Run run = runMapper.lockByRunId(runId);
        if (run == null || !RunStatus.WAITING_HUMAN.name().equals(run.getStatus())
                || !"child".equals(run.getWaitingKind())) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        if (runMapper.requeueWaitingHuman(runId, now) == 0) {
            return false;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("childSessionId", childSessionId == null ? "" : childSessionId);
        payload.put("childRunId", childRunId == null ? "" : childRunId);
        payload.put("parentRunId", runId);
        payload.put("reason", "child_finished");
        RunCommand command = new RunCommand();
        command.setOwnerType(RunStateService.OWNER_RUN);
        command.setOwnerId(runId);
        command.setKind(KIND_CHILD_RESUME);
        command.setPayloadJson(JSON.toJSONString(payload));
        String childKey = childRunId == null || childRunId.isBlank()
                ? (childSessionId == null ? "gone" : childSessionId) : childRunId;
        command.setIdempotencyKey("child:" + childKey + ":" + runId);
        commands.enqueue(command);
        log.info("[RUN] 子分支收尾唤醒父 Run: run={} parentSession={} child={}",
                runId, run.getSessionId(), childSessionId);
        RunScheduler target = scheduler.getIfAvailable();
        if (target != null) {
            target.wake(runId);
        }
        return true;
    }
}
