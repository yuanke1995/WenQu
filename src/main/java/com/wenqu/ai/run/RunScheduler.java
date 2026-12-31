package com.wenqu.ai.run;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** Run 调度器：收敛过期 lease，并把有 answer 命令的 QUEUED Run 交给 worker（DB 轮询 + 事件唤醒均可）。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RunScheduler {

    private final RunStateService states;
    private final RunInteractionService interactions;
    private final RunWorker worker;
    private final RunChildWakeService childWake;

    @Scheduled(fixedDelayString = "${wenqu.run.scheduler.poll-ms:1000}")
    public void tick() {
        try {
            reapExpired();
            childWake.recoverWaitingChildParents();
            pollQueued();
        } catch (RuntimeException e) {
            log.warn("[RUN] 调度轮次异常: {}", e.toString());
        }
    }

    public void reapExpired() {
        List<String> expired = states.findExpiredRunning(LocalDateTime.now(), 50);
        for (String runId : expired) {
            try {
                interactions.interruptExpired(runId);
            } catch (RuntimeException e) {
                log.warn("[RUN] lease 过期收敛失败 run={}: {}", runId, e.toString());
            }
        }
    }

    public void pollQueued() {
        List<String> queued = states.findQueued(20);
        for (String runId : queued) {
            worker.submitResume(runId);
        }
    }

    /** 本地事件唤醒：answer/stop 写库后立即尝试调度，不轮询等待。 */
    public void wake(String runId) {
        worker.submitResume(runId);
    }
}
