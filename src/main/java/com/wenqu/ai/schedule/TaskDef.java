package com.wenqu.ai.schedule;

import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** 周期任务的定义（不含任务体与暂停代价）：名称/说明/间隔键/节拍/启动首轮。 */
record TaskDef(String name, String desc, String configKey, LongSupplier intervalMs,
               BooleanSupplier runOnStartup) {
}
