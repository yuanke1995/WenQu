package com.wenqu.ai.schedule;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

/** 一个周期任务：间隔/启动首轮均为动态读取（每次触发前取值）。 */
final class PeriodicTask {

    final String name;
    final String desc;
    /** 间隔配置键（null=内置节拍）；暂停/恢复=改这个键的值（0=暂停），键须在 config-schema.json */
    final String configKey;
    /** 暂停代价说明（null=无特别代价）；设置页暂停确认时展示 */
    final String pauseRisk;
    /** 该任务专属可调参数（见 {@code ScheduleTaskRegistry#TASK_PARAMS}）；设置页按任务归组展示 */
    final List<String> relatedKeys;
    final LongSupplier intervalMs;
    final BooleanSupplier runOnStartup;
    /** 任务体：返回值=本轮处理量——0=空跑（成功且非手动的自动轮不落日志）；&lt;0=恒落（ALWAYS_LOG），&gt;0=有产出 */
    final IntSupplier body;
    final AtomicBoolean running = new AtomicBoolean(false);
    final AtomicLong successCount = new AtomicLong();
    final AtomicLong failCount = new AtomicLong();
    volatile long lastRunAt;
    volatile long lastFinishedAt;
    volatile String lastTrigger = "";
    volatile Boolean lastSuccess;
    volatile long lastDurationMs;
    volatile String lastError;

    PeriodicTask(String name, String desc, String configKey,
                 LongSupplier intervalMs, BooleanSupplier runOnStartup, IntSupplier body,
                 String pauseRisk, List<String> relatedKeys) {
        this.name = name;
        this.desc = desc;
        this.configKey = configKey;
        this.intervalMs = intervalMs;
        this.runOnStartup = runOnStartup;
        this.body = body;
        this.pauseRisk = pauseRisk;
        this.relatedKeys = relatedKeys == null ? List.of() : List.copyOf(relatedKeys);
    }
}
