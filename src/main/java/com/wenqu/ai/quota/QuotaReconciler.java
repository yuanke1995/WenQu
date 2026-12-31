package com.wenqu.ai.quota;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 配额计数对账任务：启动后 15 秒先跑一次，此后每 60 秒一次（以 c_ai_run 真实活跃数覆盖计数行）。 */
@Slf4j
@Component
@RequiredArgsConstructor
public class QuotaReconciler {

    private final QuotaCounterService counters;

    @Scheduled(fixedDelay = 60_000L, initialDelay = 15_000L)
    public void reconcile() {
        try {
            counters.reconcile();
        } catch (Exception e) {
            log.warn("[QUOTA] 计数对账失败（不影响业务，下个周期重试）: {}", e.getMessage());
        }
    }
}
