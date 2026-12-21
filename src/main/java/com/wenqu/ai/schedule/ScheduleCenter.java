package com.wenqu.ai.schedule;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 定时任务调度中心（工作区所有周期任务的统一注册与触发入口，新增定时任务在注册器里加一行）。
 * <p>
 * - 调度：单 daemon 调度线程按固定节拍（10s）检查各任务"距上次运行是否已达间隔"——间隔每次实时读配置，
 *   改配置（含 ≤0 暂停）即时生效无需重启，精度为一个节拍；
 * - 执行：任务体统一提交 ThreadPoolManager 线程池，慢任务不占用调度线程；
 *   上一轮未结束则本轮跳过（防重叠），失败只告警下轮重试；
 * - 可观测：每个任务带一句话说明与间隔配置键，运行统计（上次结果/耗时/下次预期）留在内存，并支持手动触发一次。
 *   执行日志（{@code c_ai_schedule_run}，设置页「定时任务」面板查看）只记有信息量的执行——失败 /
 *   手动触发 / 有实质产出；高频扫描任务空跑不落行（见 {@link ScheduleTaskRegistry#registerWork}），防心跳把日志淹掉；
 * - 放在 ApplicationReadyEvent：晚于 SchemaMigrator/所有 @PostConstruct，配置与表结构就绪。
 * 多副本：各副本独立调度，任务体需自身幂等（现有任务均满足）。
 *
 * @author yuanke
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ScheduleCenter {

    /** 调度节拍：触发精度上限（各任务间隔远大于此值，±10s 抖动可忽略） */
    private static final long TICK_MS = 10_000;

    private final ScheduleTaskRegistrar registrar;
    private final ScheduleTaskRegistry registry;

    /** 仅负责计时（daemon，随 JVM 退出），任务体都在 ThreadPoolManager 里跑 */
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "ai-schedule");
        t.setDaemon(true);
        return t;
    });

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        registrar.registerAll(registry);
        long now = System.currentTimeMillis();
        registry.verifyTaskParams();
        List<PeriodicTask> tasks = registry.tasks();
        for (PeriodicTask task : tasks) {
            if (task.runOnStartup.getAsBoolean()) {
                registry.fire(task, "startup");
            } else {
                task.lastRunAt = now; // 未跑首轮：以启动时刻为锚点，等满一个间隔再触发
            }
        }
        // 节拍循环必须整体 try-catch：ScheduledExecutorService 的任务抛异常会静默取消后续调度
        scheduler.scheduleWithFixedDelay(registry::tick, TICK_MS, TICK_MS, TimeUnit.MILLISECONDS);
        log.info("[Schedule] 定时任务调度已启动（节拍 {}s）：{}", TICK_MS / 1000, registry.taskNames());
    }

    /** 停机：先停节拍调度（不再触发新任务），池内在跑任务由 ThreadPoolManager 优雅停机收尾 */
    @jakarta.annotation.PreDestroy
    void shutdown() {
        scheduler.shutdownNow();
    }

    /**
     * 手动触发一次：复用同一防重叠 CAS 与执行管线（trigger=manual 落日志）。
     * 暂停中（间隔 ≤0）也允许手动触发——手动触发的意义就是不等到点。
     *
     * @return accepted=false 表示上一轮还在跑，本轮拒绝（不排队）
     */
    public com.wenqu.ai.vo.schedule.ScheduleTriggerVo triggerNow(String name) {
        return registry.triggerNow(name);
    }

    /** 执行日志超期物理清理（由「任务执行日志清理」任务周期调用；独立方法便于单测） */
    int purgeRunLogs(int retentionDays) {
        return registry.purgeRunLogs(retentionDays);
    }

    /**
     * 全量任务快照（设置页「定时任务」面板数据源）：注册元数据 + 实时间隔 + 内存运行统计。
     * 时间均为 epoch 毫秒（前端格式化）；从未跑完的任务 lastFinishedAt=null。
     */
    public List<com.wenqu.ai.vo.schedule.ScheduleTaskVo> snapshot() {
        return registry.snapshot();
    }
}
