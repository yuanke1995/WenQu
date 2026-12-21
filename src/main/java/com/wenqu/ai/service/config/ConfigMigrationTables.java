package com.wenqu.ai.service.config;

import java.util.List;

/**
 * 配置收敛/放宽迁移用的静态数据表（从 {@link ConfigService} 抽出的纯数据）。
 *
 * <p>收敛族清单（旧键 → 新键折算）与放宽默认值迁移的旧出厂默认值表；都是升级后首轮折算存量行用，
 * 新装库不受影响。放独立类只是让装配类不再被这些长表撑大，语义与搬迁前一致。
 */
final class ConfigMigrationTables {

    private ConfigMigrationTables() {}

    /** 合并族里各键的单位（旧键有的按小时、有的按毫秒，必须归一后才能比大小） */
    enum MergeUnit {MS, HOURS, DAYS}

    /** 一个源旧键：单位是它自己在 defaults() 里的单位 */
    record MergeSource(String key, MergeUnit unit) {
    }

    /**
     * 一族合并。
     *
     * @param intervalFamily true = 节拍族：取 <b>min</b>——清理间隔只决定「多久扫一次」，扫得勤的代价
     *                       是多几轮空扫；反过来把一个原本每小时的临时目录清理改成每日，磁盘上最脏的
     *                       两类文件要多堆 23 小时。
     *                       false = 保留期族：取 <b>max</b>——保留期决定「什么时候真删」，删短了不可回滚，
     *                       拉长了只多占几天磁盘。
     *                       两族共用一条判据：任一源键的生效值 ≤0（= 那一头本来就不清理/已暂停）
     *                       ⇒ 新键写 0 并点名，绝不把「永久保留」洗成「90 天后删光」。
     */
    record MergeFamily(String newKey, MergeUnit unit, boolean intervalFamily,
                               String humanName, List<MergeSource> sources) {
    }

    /**
     * 收敛族清单：旧键已从 defaults() 与 schema 移除，存量库旧行由 schema.sql 启动时幂等删除；
     * 本合并只服务升级后首轮折算存量行。
     */
    static final List<MergeFamily> MERGED_FAMILIES = List.of(
            new MergeFamily("cleanup.intervalMs", MergeUnit.MS, true, "清理/回收共用节拍", List.of(
                    new MergeSource("images.chatCleanupIntervalMs", MergeUnit.MS),
                    new MergeSource("chat.uploadCleanupIntervalMs", MergeUnit.MS),
                    new MergeSource("tool.spillCleanupIntervalMs", MergeUnit.MS),
                    new MergeSource("cleanup.sessionCleanupIntervalMs", MergeUnit.MS),
                    new MergeSource("artifact.cleanupIntervalMs", MergeUnit.MS),
                    new MergeSource("chat.sessionLogArchive.cleanupIntervalMs", MergeUnit.MS),
                    new MergeSource("chat.scratchCleanupIntervalMs", MergeUnit.MS),
                    new MergeSource("workflow.runCleanupIntervalMs", MergeUnit.MS),
                    new MergeSource("schedule.runLogCleanupIntervalMs", MergeUnit.MS),
                    new MergeSource("notification.cleanupIntervalMs", MergeUnit.MS))),
            // 保留期三族：单位不同的旧键（小时 / 毫秒 / 天）先归一到「天」再取 max，向上取整。
            new MergeFamily("cleanup.tempFileRetentionDays", MergeUnit.DAYS, false, "临时件保留期", List.of(
                    new MergeSource("chat.uploadRetentionHours", MergeUnit.HOURS),
                    new MergeSource("chat.scratchRetentionHours", MergeUnit.HOURS),
                    new MergeSource("cleanup.toolSpillRetentionDays", MergeUnit.DAYS),
                    new MergeSource("schedule.runLogRetentionDays", MergeUnit.DAYS),
                    new MergeSource("images.chatRetentionMillis", MergeUnit.MS))),
            new MergeFamily("cleanup.recordRetentionDays", MergeUnit.DAYS, false, "过程记录保留期", List.of(
                    new MergeSource("cleanup.sessionRetentionDays", MergeUnit.DAYS),
                    new MergeSource("cleanup.sessionEventRetentionDays", MergeUnit.DAYS),
                    new MergeSource("cleanup.visitorIdleDays", MergeUnit.DAYS),
                    new MergeSource("notification.retentionDays", MergeUnit.DAYS),
                    new MergeSource("workflow.runLogRetentionDays", MergeUnit.DAYS),
                    new MergeSource("chat.agentscopeJournalRotateKeepDays", MergeUnit.DAYS))),
            new MergeFamily("cleanup.assetRetentionDays", MergeUnit.DAYS, false, "用户资产保留期", List.of(
                    new MergeSource("artifact.retentionDays", MergeUnit.DAYS),
                    new MergeSource("chat.sessionLogArchive.keepDays", MergeUnit.DAYS))));

    /**
     * 放宽默认值迁移用的旧出厂默认值表：键 → 旧出厂默认值（存储层口径）。
     * <p>新值不在这里登记——迁移与判据四都直接取 {@link #defaults()}，两层永远同源。
     * 清单与 {@code config-schema.json} 的 def 修订一一对应（A 类 0/false、B1 两键、B2 取上限、share 游客额度）。
     */
    static final List<String[]> RELAXED_OLD_DEFAULTS = List.of(
            new String[]{"chat.goal.maxCompletionChecks", "2"},
            new String[]{"chat.goal.maxVerifyFailures", "5"},
            new String[]{"ratelimit.enabled", "true"},
            new String[]{"agent.maxToolSteps", "15"},
            new String[]{"webSearch.maxCallsPerTurn", "2"},
            new String[]{"webSearch.maxResults", "5"},
            new String[]{"webSearch.timeoutMs", "8000"},
            new String[]{"scheduled.maxPerUser", "20"},
            new String[]{"scheduled.timeoutMs", "300000"},
            new String[]{"sandbox.maxPerUser", "2"},
            new String[]{"sandbox.projectUploadMaxMb", "100"},
            new String[]{"sandbox.commandTimeoutSeconds", "180"},
            new String[]{"tool.spillMaxMbPerUser", "200"},
            new String[]{"context.maxBlocksPerDoc", "3"},
            new String[]{"context.maxBlocksPerKb", "4"},
            new String[]{"chat.sseTimeoutMs", "300000"},
            new String[]{"chat.modelStallTimeoutMs", "60000"},
            new String[]{"chat.agentscopeMaxIters", "12"},
            new String[]{"chat.approvalTimeoutMs", "120000"},
            new String[]{"chat.askTimeoutMs", "600000"},
            new String[]{"chat.planTimeoutMs", "600000"},
            new String[]{"chat.asyncWorkspaceMax", "2"},
            new String[]{"chat.maxImagesPerMessage", "9"},
            new String[]{"chat.maxImageMb", "10"},
            new String[]{"chat.maxQuestionChars", "8000"},
            new String[]{"upload.maxFileSize", "209715200"},
            new String[]{"parse.queue.capacity", "500"},
            new String[]{"parse.taskTimeoutMs", "1200000"},
            new String[]{"parse.retryMaxAttempts", "3"},
            new String[]{"httpTool.timeoutMs", "10000"},
            new String[]{"workflow.runTimeoutSeconds", "600"},
            new String[]{"workflow.subagentTimeoutMs", "180000"},
            new String[]{"workflow.maxSteps", "50"},
            new String[]{"workflow.runQueueCapacity", "50"},
            new String[]{"agentEval.maxCases", "30"},
            new String[]{"agentEval.thresholdRate", "80"},
            new String[]{"graphrag.maxTriplesPerChunk", "10"},
            new String[]{"share.guestDailyTurns", "200"},
            new String[]{"share.guestDailyTurnsPerVisitor", "20"},
            new String[]{"share.guestDailyTokens", "2000000"});
}
