package com.wenqu.ai.schedule;

import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

/** 周期任务注册信息包：描述三元组 + 节拍/启动行为 + 任务体 + 暂停代价。 */
record TaskSpec(String name, String desc, String configKey, LongSupplier intervalMs,
                BooleanSupplier runOnStartup, IntSupplier body, String pauseRisk) {
}
