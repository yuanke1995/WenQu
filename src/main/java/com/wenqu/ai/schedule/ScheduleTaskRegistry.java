package com.wenqu.ai.schedule;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntSupplier;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import com.wenqu.ai.config.ConfigSchemaService;
import com.wenqu.ai.service.task.TaskChannels;
import com.wenqu.ai.service.task.TaskEventHub;
import com.wenqu.ai.thread.ThreadPoolManager;
import com.wenqu.ai.vo.schedule.ScheduleTaskVo;
import com.wenqu.ai.vo.schedule.ScheduleTriggerVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 周期任务注册表与执行：任务参数表、手动触发、运行统计与快照。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class ScheduleTaskRegistry {

    /** 调度节拍：触发精度上限（各任务间隔远大于此值，±10s 抖动可忽略） */
    private static final long TICK_MS = 10_000;
    /**
     * 间隔下限：与调度节拍同值，即"一个节拍"。
     * <p>节拍本身已经是天然且足够的打爆保护：调度线程 10s 才醒一次，
     * 任何任务都不可能跑得比一个节拍更密，所以下限对齐节拍即可，不需要额外抬到分钟级。
     * 该常量同时用于 {@link #tick()} 的触发判定与 {@link #snapshot()} 的下次预计，
     * 两处共用同一个值 ⇒ 界面显示的间隔与实际触发周期永远一致。
     */
    private static final long MIN_INTERVAL_MS = TICK_MS;
    /**
     * 任务体返回值哨兵：&lt;0 表示无「处理量」语义，每轮完成恒落执行日志
     * （register 的 Runnable 任务体统一包装为该值；registerWork 返回负数同样按恒落处理，防误算漏记）。
     */
    private static final int ALWAYS_LOG = -1;

    private final List<PeriodicTask> tasks = new ArrayList<>();
    private final ConfigSchemaService configSchemaService;
    private final ScheduleRunLogs runLogs;
    private final TaskEventHub eventHub;

    List<PeriodicTask> tasks() {
        return tasks;
    }

    String taskNames() {
        return tasks.stream().map(t -> t.name).collect(Collectors.joining("、"));
    }

    void register(TaskDef def, Runnable body) {
        register(new TaskSpec(def.name(), def.desc(), def.configKey(), def.intervalMs(),
                def.runOnStartup(), null, null), body);
    }

    /**
     * 注册「空跑不记」型周期任务（高频扫描类，如解析队列 10s 级扫描）：任务体返回本轮处理量，
     * 成功且处理量为 0 且非手动触发时不落执行日志——这类任务空跑占日志九成以上，会把失败与
     * 有效执行淹掉；失败、手动触发、有处理量照常落行。运行统计（内存）与 {@link #register} 一致。
     * <p>任务体返回 0 = 本轮空跑（免记）；返回 &gt;0 = 处理量；返回负数同样恒落行（见 {@link #ALWAYS_LOG}）。
     */
    void registerWork(TaskDef def, IntSupplier body) {
        registerWork(new TaskSpec(def.name(), def.desc(), def.configKey(), def.intervalMs(),
                def.runOnStartup(), body, null));
    }

    /**
     * 注册周期任务，{@code pauseRisk} 为暂停该任务的代价说明（null=无特别代价）。
     * <p>暂停本身只是「间隔写 0」，没有技术阻力；但个别任务停掉后会留下不易察觉的副作用
     * （如挂起的工作流永不落终态、Redis 断线期间配置变更静默丢失）。这类任务的注册处显式给出
     * 一句话代价，经 {@link #snapshot()} 下发给设置页，在暂停确认弹窗里展示——避免管理员
     * 在不知情的情况下关掉自愈机制。
     * <p>该任务的专属可调参数不在这里传，而是按任务名从 {@link #TASK_PARAMS} 取——
     * 17 处注册点各写一遍参数清单，必然出现「改了 A 任务漏改 B 任务」的漂移；
     * 集中在一张表里，且启动时校验表与注册任务名一一对应。
     */
    void register(TaskSpec spec, Runnable body) {
        IntSupplier alwaysLog = () -> {
            body.run();
            return ALWAYS_LOG;
        };
        tasks.add(new PeriodicTask(spec.name(), spec.desc(), spec.configKey(), spec.intervalMs(),
                spec.runOnStartup(), alwaysLog, spec.pauseRisk(),
                TASK_PARAMS.getOrDefault(spec.name(), List.of())));
    }

    /** {@link #registerWork} 的带暂停代价版本（pauseRisk 语义见同名参数处） */
    void registerWork(TaskSpec spec) {
        tasks.add(new PeriodicTask(spec.name(), spec.desc(), spec.configKey(), spec.intervalMs(),
                spec.runOnStartup(), spec.body(), spec.pauseRisk(),
                TASK_PARAMS.getOrDefault(spec.name(), List.of())));
    }

    /**
     * 每个周期任务的「专属可调参数」：只登记**该任务自身行为**的旋钮（保留期、并发、阈值、总量上限等），
     * 间隔键不在其中（单独成列）。设置页据此把参数按任务归组，避免所有参数平铺在一张长表单里、
     * 管理员无法判断某个旋钮该在哪调。
     * <p>登记纪律：
     * <ul>
     *   <li>只写**确实影响本任务**的键，且必须是 {@code config-schema.json} 里可编辑的键
     *       （{@link ConfigSchemaService#isEditable}，快照里会过滤掉不可编辑的）；
     *   <li>不写任务体顺带读到、但属于别的子系统通用配置的键（如关键词引擎连接、问答链路参数）——
     *       那些归它们自己的面板，写进来会让"这个旋钮管谁"变模糊；
     *   <li>一个键可被多个任务登记（如 notification.dedupWindow），前端按任务分组展示，不影响原表单。
     * </ul>
     * 键名写错不会有任何症状（快照里被 isEditable 滤掉＝界面少一项），故启动时
     * 对照 schema 逐个校验并告警——避免"配了但界面不显示"这类静默失效。
     */
    private static final Map<String, List<String>> TASK_PARAMS = Map.ofEntries(
            Map.entry("临时件清理", List.of("cleanup.tempFileRetentionDays")),
            Map.entry("过程记录清理", List.of("cleanup.recordRetentionDays", "ops.checkupRetentionDays",
                    "notification.dedupWindow")),
            Map.entry("用户资产清理", List.of("cleanup.assetRetentionDays")),
            Map.entry("检索评估自动体检", List.of("eval.judgeEnabled", "eval.judgeModel", "eval.autoThresholdPct",
                    "eval.gateMinCases", "eval.gateMinVerifiedPct", "eval.gateThreshold")),
            Map.entry("定时智能体任务", List.of("scheduled.maxPerUser", "scheduled.timeoutMs", "scheduled.runRetentionDays")),
            Map.entry("文档解析队列扫描", List.of("parse.queue.capacity",
                "parse.concurrency",
                    "parse.taskLeaseSeconds", "parse.taskTimeoutMs", "parse.embedConcurrency",
                        "parse.ocrGateConcurrency")),
            Map.entry("沙盒空闲回收", List.of("sandbox.idleReleaseMinutes")),
            Map.entry("长任务接续扫描", List.of("chat.turnResumeWindowMinutes")),
            Map.entry("工作流定时触发", List.of("workflow.maxSteps", "workflow.runTimeoutSeconds",
                    "workflow.subagentTimeoutMs", "workflow.maxConcurrentRuns", "workflow.runQueueCapacity")),
            Map.entry("Trace 线上采样", List.of("trace.sampleRandomDaily", "trace.sampleNoHitDaily")),
            Map.entry("系统巡检", List.of("ops.checkupAlertEnabled"))
    );

    /**
     * 启动自检：{@link #TASK_PARAMS} 的表名必须与实际注册的任务名一一对应，且其中每个键
     * 都必须在 config-schema.json 里可编辑。两类写错（任务改名 / 键名拼错）都不会抛异常，
     * 只表现为设置页少显示一个旋钮——属于最难自查的静默失效，故启动即告警。
     */
    void verifyTaskParams() {
        java.util.Set<String> registered = tasks.stream().map(t -> t.name).collect(Collectors.toSet());
        for (String name : TASK_PARAMS.keySet()) {
            if (!registered.contains(name)) {
                log.warn("[Schedule] TASK_PARAMS 里的任务名「{}」没有对应的注册任务（任务可能已改名）", name);
            }
        }
        for (PeriodicTask t : tasks) {
            if (!TASK_PARAMS.containsKey(t.name) && t.configKey != null) {
                log.debug("[Schedule] 任务「{}」未登记专属参数（只有间隔可调）", t.name);
            }
        }
        for (Map.Entry<String, List<String>> e : TASK_PARAMS.entrySet()) {
            for (String key : e.getValue()) {
                if (!configSchemaService.isEditable(key)) {
                    log.warn("[Schedule] TASK_PARAMS 中「{}」的键 {} 在 config-schema.json 不可编辑，界面不会显示",
                            e.getKey(), key);
                }
            }
        }
    }

    void tick() {
        try {
            long now = System.currentTimeMillis();
            for (PeriodicTask task : tasks) {
                long interval = task.intervalMs.getAsLong();
                if (interval <= 0){ continue; }// ≤0=暂停（改回正值下个节拍自动恢复）// ≤0=暂停（改回正值下个节拍自动恢复）
                if (now - task.lastRunAt >= Math.max(interval, MIN_INTERVAL_MS)){ fire(task, "auto"); }
            }
        } catch (Exception e) {
            log.warn("[Schedule] 调度节拍异常（忽略继续）: {}", e.getMessage());
        }
    }

    /** 周期/启动首轮触发：只登记锚点与触发方式，任务体投线程池（防重叠 CAS 在任务体内做） */
    void fire(PeriodicTask task, String trigger) {
        task.lastRunAt = System.currentTimeMillis();
        task.lastTrigger = trigger;
        ThreadPoolManager.execute(() -> {
            // 防重叠 CAS 放在任务体内：提交被拒绝丢弃（队列满）不影响下轮重试
            if (!task.running.compareAndSet(false, true)){ return; }
            runBody(task);
        });
    }

    /**
     * 手动触发一次：复用同一防重叠 CAS 与执行管线（trigger=manual 落日志）。
     * 暂停中（间隔 ≤0）也允许手动触发——手动触发的意义就是不等到点。
     *
     * @return accepted=false 表示上一轮还在跑，本轮拒绝（不排队）
     */
    public ScheduleTriggerVo triggerNow(String name) {
        PeriodicTask task = tasks.stream().filter(t -> t.name.equals(name)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("未知定时任务: " + name));
        if (!task.running.compareAndSet(false, true)) {
            return new ScheduleTriggerVo(false, "该任务上一轮还在执行中，已拒绝重复触发");
        }
        task.lastRunAt = System.currentTimeMillis();
        task.lastTrigger = "manual";
        // 提交被拒（队列满/池关闭）时 lambda 永不执行，runBody finally 里的复位就够不着——
        // running 永久 true：之后自动触发每轮 CAS 失败白跑、手动触发永远「上一轮还在执行中」，直到重启
        if (!ThreadPoolManager.execute(() -> runBody(task))) {
            task.running.set(false);
            return new ScheduleTriggerVo(false, "线程池繁忙，本轮未执行，请稍后再试");
        }
        return new ScheduleTriggerVo(true, null);
    }

    /** 任务体执行 + 运行统计 + 按策略落执行日志（空跑不记；调用方已持有 running=true） */
    private void runBody(PeriodicTask task) {
        long startMs = System.currentTimeMillis();
        long startNano = System.nanoTime();
        boolean success;
        String error = null;
        int processed = ALWAYS_LOG;   // 任务体未及返回（抛异常）按恒落处理，失败必可见
        try {
            log.debug("[Schedule] 定时任务触发: {}", task.name);
            processed = task.body.getAsInt();
            success = true;
        } catch (Exception e) {
            success = false;
            error = e.getMessage() == null ? e.toString() : e.getMessage();
            log.warn("[Schedule] 定时任务「{}」执行失败（下轮重试）: {}", task.name, error);
        } finally {
            task.running.set(false);
        }
        long durationMs = (System.nanoTime() - startNano) / 1_000_000;
        // ---- 内存统计（同任务防重叠，单写者；计数器用 AtomicLong 防跨界竞争）----
        task.lastFinishedAt = System.currentTimeMillis();
        task.lastSuccess = success;
        task.lastDurationMs = durationMs;
        task.lastError = error;
        (success ? task.successCount : task.failCount).incrementAndGet();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("name", task.name);
        payload.put("success", success);
        payload.put("trigger", task.lastTrigger);
        eventHub.publish(TaskChannels.SCHEDULE, "schedule", payload);
        // ---- 执行日志落库（只落完成态，一次 insert；失败不影响任务本身，仅告警）----
        // 空跑不记：处理量=0 的成功自动轮（如解析队列扫描没抢到任务）不落行——10s 级任务空跑
        // 日积上万行会把失败/有效执行淹掉；手动触发必落（用户点了要看反馈），失败必落（error 上方已判）。
        boolean idleNoop = success && processed == 0 && !"manual".equals(task.lastTrigger);
        if (!idleNoop) {
            runLogs.insertRunLog(new ScheduleRunLogs.RunLogEntry(task.name, task.lastTrigger, success,
                    error, durationMs, startMs));
        }
    }

    int purgeRunLogs(int retentionDays) {
        return runLogs.purgeRunLogs(retentionDays);
    }

    /**
     * 全量任务快照（设置页「定时任务」面板数据源）：注册元数据 + 实时间隔 + 内存运行统计。
     * 时间均为 epoch 毫秒（前端格式化）；从未跑完的任务 lastFinishedAt=null。
     */
    public List<ScheduleTaskVo> snapshot() {
        long now = System.currentTimeMillis();
        List<ScheduleTaskVo> out = new ArrayList<>(tasks.size());
        for (PeriodicTask t : tasks) {
            long interval = t.intervalMs.getAsLong();
            out.add(new ScheduleTaskVo(
                    t.name,
                    t.desc,
                    t.configKey,
                    // 键必须在 config-schema.json 才可经设置页写值（暂停/恢复=改间隔配置，非编辑键只展示）
                    t.configKey != null && configSchemaService.isEditable(t.configKey),
                    // 暂停代价说明（仅少数任务非空）；设置页暂停确认弹窗展示，避免误关自愈机制
                    t.pauseRisk,
                    interval,
                    // 该任务专属可调参数（仅保留 schema 里可编辑的键）：设置页按任务归组，避免管理员
                    // 在一张平铺长表单里猜「这个旋钮管谁」。不可编辑的键在此滤掉，不外泄到界面。
                    t.relatedKeys.stream().filter(configSchemaService::isEditable).toList(),
                    interval <= 0,
                    t.running.get(),
                    t.lastTrigger,
                    t.lastRunAt,
                    t.lastFinishedAt,
                    t.lastSuccess,
                    t.lastDurationMs,
                    t.lastError,
                    t.successCount.get(),
                    t.failCount.get(),
                    interval <= 0 ? null : t.lastRunAt + Math.max(interval, MIN_INTERVAL_MS),
                    now));
        }
        return out;
    }
}
