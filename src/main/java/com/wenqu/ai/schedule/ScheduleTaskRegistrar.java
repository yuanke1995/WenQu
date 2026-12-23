package com.wenqu.ai.schedule;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntSupplier;
import org.springframework.stereotype.Component;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.service.config.ConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 周期任务注册处：把所有定时任务的任务体、间隔键与说明集中登记到 {@link ScheduleTaskRegistry}。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class ScheduleTaskRegistrar {

    /** 定时智能体任务扫描：与解析队列同为「到点即派」型，分钟级会让用户觉得没按时跑 */
    private static final int SCHEDULED_SCAN_INTERVAL_MS = 30_000;
    /** 解析队列扫描：上传/重解析全靠它推动，慢一档用户就在「排队中」多等一档 */
    private static final int PARSE_QUEUE_SCAN_INTERVAL_MS = 5_000;
    /** 网页源刷新扫描：刷新的是外部 url，分钟级延迟对内容无损 */
    private static final int WEB_REFRESH_SCAN_INTERVAL_MS = 60_000;
    /** 孤儿轮接续扫描：进程重启后把中断的那一轮收口，两分钟内可见即可 */
    private static final int TURN_RESUME_SCAN_INTERVAL_MS = 120_000;
    /** 工作流审批超时回收 */
    private static final int WF_APPROVAL_REAP_INTERVAL_MS = 60_000;
    /** 工作流定时触发扫描 */
    private static final int WF_SCHEDULE_SCAN_INTERVAL_MS = 30_000;
    /** 配置缓存兜底刷新：正常路径走 Redis 广播即时生效，这里只补订阅断线期间漏掉的变更 */
    private static final int CONFIG_RELOAD_INTERVAL_MS = 5 * 60 * 1000;

    private final ScheduleCleanupDeps cleanup;
    private final ScheduleOpsDeps ops;
    private final ConfigService configService;

    void registerAll(ScheduleTaskRegistry registry) {


        // ==================== 周期任务注册处 ====================
        // register：任务体为 Runnable，每轮完成必落一行执行日志（低频任务——每次跑都有信息量）；
        // registerWork：任务体返回本轮处理量（int），成功且处理量=0 且非手动触发时不落行
        //   （高频扫描任务——空跑占其日志九成以上）；失败/手动触发/有产出照常落行。两者运行统计一致。
        // 其余参数：名称 / 一句话说明 / 间隔配置键（null=内置节拍；键必须是 config-schema.json
        // 里的 backendKey 才能在界面暂停）/ 间隔(ms)动态读取（≤0=暂停）/ 启动首轮。

        // ==================== 保留期清理（4 个任务，共用 cleanup.intervalMs）====================
        // 这里原先是 13 个各自注册的清理任务：同频、同暂停旋钮（停任一个会连带全部），却在运行状态页
        // 铺了十几行「看起来各不相同」的条目。按「删错了能不能救回来」的保留期三档（临时件 / 过程记录 /
        // 用户资产）加固定合规留存合并成 4 个——同档清理项本就该同生共死，拆开只会制造「改了 A 忘了 B」。
        // 组内每项经 runCleanupSteps 独立兜异常：一项失败不阻断同组其余项，有失败才把任务行翻红。
        // 保留期 ≤0 = 不清理；各清理方法内部有同一判定，只有调用方传天数的少数项需在此先守住。
        registerRetentionTempTasks(registry);
        registerRetentionAssetTasks(registry);
        registerScheduledCheckTasks(registry);
        registerAgentAndSourceTasks(registry);
        registerParseAndWebTasks(registry);
        registerSandboxAndResumeTasks(registry);
        registerWorkflowTasks(registry);
        registerWorkflowAndWebhookTasks(registry);
        registerTraceTasks(registry);
    }

    private void registerRetentionTempTasks(ScheduleTaskRegistry registry) {
        // 临时件：聊天图片（data/images/chat）、聊天附件（chat-uploads）、工具大输出外溢原文
        //（「查看完整输出」读回的副本）、调度执行日志、聊天档宿主临时目录。
        // 多留几天只占磁盘、删早了也能忍——五类同属临时件档，共用同一个保留期键。
        registry.register(new TaskDef(
                "临时件清理", "删除超过 cleanup.tempFileRetentionDays 的聊天图片/附件、工具外溢原文、调度执行日志与聊天档临时目录（≤0 = 不清理）",
                "cleanup.intervalMs",
                this::cleanupIntervalMs,
                () -> false),
                () -> {
                    int days = tempFileRetentionDays();
                    if (days <= 0){ return; }// ≤0 = 不清理（负值传给按时间戳比的清理方法会变成「全删」）// ≤0 = 不清理（负值传给按时间戳比的清理方法会变成「全删」）
                    Map<String, IntSupplier> steps = new LinkedHashMap<>();
                    steps.put("聊天图片", () -> {
                        cleanup.userImageService.cleanupChatImages(days * 24L * 3600_000L);
                        return 0;
                    });
                    steps.put("聊天附件", cleanup.chatUploadService::cleanupExpired);
                    steps.put("工具外溢原文", cleanup.toolSpillService::purgeExpired);
                    steps.put("调度执行日志", () -> registry.purgeRunLogs(days));
                    steps.put("聊天档临时目录", cleanup.sandboxService::cleanupChatScratch);
                    runCleanupSteps("临时件清理", steps);
                });

        // 过程记录：排障与回溯的现场——超保留期的已软删会话/消息/已停用分享、闲置超期的访客会话
        //（分享页与 MCP 端点产生的会话没有主人会去删）、会话事件账本、站内通知、工作流运行记录
        //（挂起审批的 run 排除）、巡检历史报告、定时任务执行记录（每任务另保最近 100 条，结果会话不删）。
        // 多数项走 cleanup.recordRetentionDays；巡检报告与定时执行记录各走自己的保留期键，
        // 所以这里不按 record 的 ≤0 短路整组——「永久保留过程记录」不该顺带停掉另外两项。
        registry.register(new TaskDef("过程记录清理", "删除超过保留期的会话/消息/停用分享、访客会话、会话事件账本、站内通知、工作流运行记录、"
                        + "巡检报告与定时任务执行记录（cleanup.recordRetentionDays 为主，巡检与定时执行记录各走自己的保留期键）",
                "cleanup.intervalMs",
                this::cleanupIntervalMs,
                () -> false),
                () -> {
                    int days = recordRetentionDays();
                    int opsDays = configService.getInt("ops.checkupRetentionDays",
                            ConfigDefaults.OPS_CHECKUP_RETENTION_DAYS);
                    Map<String, IntSupplier> steps = new LinkedHashMap<>();
                    steps.put("会话/消息/分享", () -> {
                        cleanup.sessionService.purgeExpired(days);
                        return 0;
                    });
                    steps.put("访客会话", () -> cleanup.sessionService.purgeStaleVisitorSessions(days));
                    // 会话自动归档：按用户个人设置（session.autoArchiveEnabled/Days）搬状态不删数据，
                    // 与保留期清理无关（归档会话仍走本组的保留期口径），每日一次即可（内置节拍，逐用户读设置）
                    steps.put("会话自动归档", () -> cleanup.sessionArchiveService.autoArchiveInactive());
                    steps.put("会话事件账本", () -> cleanup.sessionEventService.purgeExpired(days));
                    steps.put("站内通知", () -> cleanup.notificationService.cleanupExpired(days));
                    // cleanupExpiredRuns 不自己兜 ≤0（负天数会算成未来时刻＝全删），这里必须先守住
                    steps.put("工作流运行记录", () -> days <= 0 ? 0 : cleanup.workflowService.cleanupExpiredRuns(days));
                    steps.put("巡检报告", () -> cleanup.opsCheckupService.purgeExpired(opsDays));
                    steps.put("定时任务执行记录", cleanup.scheduledJobService::purgeRuns);
                    runCleanupSteps("过程记录清理", steps);
                });
    }

    private void registerRetentionAssetTasks(ScheduleTaskRegistry registry) {
        // 用户资产：产物（按用户归属持久化）与框架会话事件日志归档（按会话摊在磁盘上的份份 JSONL），
        // 外加换代搬走的旧代次（rotated/ 下，随「会话数 × 换代次数」增长，比归档涨得更快）。
        // 归档与产物删了用户真的找不回来，所以归最长的一档；旧代次属过程记录档，各自 ≤0 = 不清理。
        registry.register(new TaskDef("用户资产清理", "删除超过保留期的产物、会话日志归档文件与换代搬走的旧日志目录（产物/归档 cleanup.assetRetentionDays、"
                        + "旧代次 cleanup.recordRetentionDays，≤0 = 不清理）",
                "cleanup.intervalMs",
                this::cleanupIntervalMs,
                () -> false),
                () -> {
                    Map<String, IntSupplier> steps = new LinkedHashMap<>();
                    steps.put("产物", () -> cleanup.artifactService.cleanupExpired(assetRetentionDays()));
                    steps.put("会话日志归档", cleanup.sessionLogArchive::cleanupExpired);
                    steps.put("换代旧日志", () -> {
                        cleanup.journalRotation.cleanupRotated();
                        return 0;
                    });
                    runCleanupSteps("用户资产清理", steps);
                });

        // 合规留存：审计事件固定 365 天、市场安装流水固定 180 天——口径由制度定，不与三档共用旋钮。
        // 合规要的是「留够」而不是「永不清」，清理动作固定跑：不跑就等于表无限长，最后没人敢查。
        registry.register(new TaskDef("合规留存清理", "删除超过固定保留期的统一审计事件（365 天）与市场安装流水（180 天），口径固定不做成参数",
                "cleanup.intervalMs",
                this::cleanupIntervalMs,
                () -> false),
                () -> {
                    Map<String, IntSupplier> steps = new LinkedHashMap<>();
                    steps.put("审计事件", cleanup.auditService::purgeExpired);
                    steps.put("市场安装流水", () -> {
                        cleanup.marketService.cleanupInstallLogs();
                        return 0;
                    });
                    runCleanupSteps("合规留存清理", steps);
                });
    }

    private void registerScheduledCheckTasks(ScheduleTaskRegistry registry) {
        // 系统巡检：后台按配置节拍跑一次（逐租户绑定，登录安全态势才看得到各租户的锁定账号）。
        // 报告落库后，趋势、历史与 fail 告警都从这里长出来；手动「立即巡检」不受这个间隔影响。
        registry.register(new TaskDef(
                "系统巡检", "按配置节拍对运行状态做一次全面体检，报告落库；fail 时给管理员发站内通知（间隔 ops.checkupIntervalMs，≤0=暂停自动巡检）",
                "ops.checkupIntervalMs",
                () -> configService.getInt("ops.checkupIntervalMs", ConfigDefaults.OPS_CHECKUP_INTERVAL_MS),
                () -> false),
                () -> cleanup.opsCheckupService.runScheduled());

        // 检索质量自动体检：按线上参数跑评估集并与上期对比（间隔 eval.autoIntervalMs，默认每日；≤0 停用）。
        // 评估集为空自动跳过并记录（生成评估集后无需重启即生效）；下滑结论落在 eval.lastReport 供看板红绿灯
        registry.register(new TaskDef("检索评估自动体检", "按线上参数跑检索评估集并与上期对比，结论落 eval.lastReport 供看板红绿灯（评估集为空自动跳过）",
                "eval.autoIntervalMs",
                () -> configService.getInt("eval.autoIntervalMs", 86_400_000),
                () -> false),
                () -> ops.retrievalEvalRunService.runScheduledCheck());

        // 检索评估标签治理：月度扫描失效 gold / 弱监督未确认 / 无答案误答（间隔 eval.governanceIntervalMs，≤0=暂停）。
        // 只发现不自动改标签——自动改标签会把评估尺子本身改坏；结果落 c_ai_retrieval_eval_governance 供质量页处理。
        registry.register(new TaskDef(
                "检索评估标签治理", "月度扫描失效 gold、弱监督未确认、无答案误答，结果落标签治理清单（间隔 eval.governanceIntervalMs，≤0=暂停）",
                "eval.governanceIntervalMs",
                () -> configService.getLong("eval.governanceIntervalMs", 2_592_000_000L),
                () -> false),
                () -> ops.retrievalEvalGovernanceService.scan(null, "scheduler"));

        // 数据看板阈值告警：无命中率 / 满意率越过阈值时给管理员发站内通知（同类未读合并，不刷屏）。
        // 间隔可配（dashboard.alertIntervalMs，默认 6 小时；≤0=暂停），阈值见 dashboard.noHitAlertRate / likeAlertRate
        registry.register(new TaskDef("数据看板阈值告警", "近 7 天无命中率或满意率越过阈值时给管理员发站内通知（间隔 dashboard.alertIntervalMs，≤0=暂停）",
                "dashboard.alertIntervalMs",
                () -> configService.getInt("dashboard.alertIntervalMs", ConfigDefaults.DASHBOARD_ALERT_INTERVAL_MS),
                () -> false),
                () -> ops.dashboardService.checkAlertsAndNotify());
        // 数据看板周报：每周一一份「健康度 + 待办」摘要。任务按日检查、只在周一且当天未发时发送，
        // 避免「重启后周期漂移」把周报发到周三；间隔 dashboard.weeklyReportIntervalMs（≤0=暂停）
        registry.register(new TaskDef("数据看板周报", "每周一给管理员发一份健康度与待办闭环摘要（每天检查一次；dashboard.weeklyReportIntervalMs≤0=暂停）",
                "dashboard.weeklyReportIntervalMs",
                () -> configService.getInt("dashboard.weeklyReportIntervalMs",
                        ConfigDefaults.DASHBOARD_WEEKLY_INTERVAL_MS),
                () -> true),   // 启动即检查一次：周一重启也能补上当天周报
                () -> ops.dashboardService.sendWeeklyReportIfDue());
        // 配置缓存兜底刷新：Redis 订阅断线期间错过的变更由周期全量重读补齐（内置节拍 5 分钟）。
        // 不做成参数：正常路径走广播即时生效，这个补偿轮没有「调快一点」的收益，暂停它只在订阅
        // 恰好断线时才有代价——把它做成可暂停的旋钮，等于给运维留一个能安静关掉自愈的开关。
        registry.register(new TaskDef("配置缓存兜底刷新", "Redis 订阅断线期间错过的配置变更由周期全量重读补齐（内置节拍 5 分钟，不可暂停）",
                null,   // 内置节拍：不做成参数（下面是它真正的家）
                () -> CONFIG_RELOAD_INTERVAL_MS,
                () -> false),
                () -> configService.reload());
    }

    private void registerAgentAndSourceTasks(ScheduleTaskRegistry registry) {
        // 定时执行智能体：扫描到期的用户任务并派发（内置节拍 30s）。
        // 任务体只做"扫描 + 投递到线程池"，实际执行在别的池线程里跑，所以不会被几十秒的长任务拖住。
        // 返回本轮派发数——空跑（无到期任务）不落执行日志。
        registry.registerWork(new TaskDef("定时智能体任务", "扫描到期的用户定时任务并派发执行",
                null,   // 内置节拍：不做成参数（下面是它真正的家）
                () -> SCHEDULED_SCAN_INTERVAL_MS,
                () -> false),
                () -> cleanup.scheduledJobService.tick());
    }

    private void registerParseAndWebTasks(ScheduleTaskRegistry registry) {
        // 文档解析队列扫描：把 c_ai_parse_task 里到期的任务抢占后投给 worker 池执行（内置节拍 5s，不可暂停）。
        // 上传/重解析只往这张表登记一行，解析全靠这里的扫描器推动——批量上传不会因为"队列内存溢出/满"丢任务。
        // 返回本轮抢占数：空跑（无到期任务）不落执行日志；扫描失败上抛落失败行（scan 内部不再吞异常）。
        registry.registerWork(new TaskSpec(
                "文档解析队列扫描",
                "把 c_ai_parse_task 里到期的解析任务抢占后投给 worker 池执行（上传/重解析全靠它推动）",
                null,   // 内置节拍：不做成参数（下面是它真正的家）
                () -> PARSE_QUEUE_SCAN_INTERVAL_MS,
                () -> false,
                () -> ops.parseQueueService.scan(),
                "暂停后：上传与「重新解析」只往队列登记一行，没有扫描器推动——文档会一直停在「排队中/解析中」不再变化，"
                        + "界面上看不出是卡住还是在跑；把间隔改回正数即自动继续，已登记的任务不丢。"));
        // 网页源定时刷新：扫描到期且开启自动刷新的 url 文档，重新抓网+同名替换重建（内置节拍 60s）。
        // 复用 importFromUrl 全套入库链路，next_refresh_at 推进保证单实例不重复触发；刷新失败 fail-loud 不中断其他文档。
        // 返回本轮处理数（含刷失败的文档，逐文档失败不使任务行变红）：空跑（无到期文档）不落执行日志。
        registry.registerWork(new TaskDef("网页源定时刷新", "扫描到期且开启自动刷新的 url 文档，重新抓网+同名替换重建",
                null,   // 内置节拍：不做成参数（下面是它真正的家）
                () -> WEB_REFRESH_SCAN_INTERVAL_MS,
                () -> false),
                () -> ops.documentService.refreshDueWebSources());
    }

    private void registerSandboxAndResumeTasks(ScheduleTaskRegistry registry) {
        // 沙盒空闲回收：本工程沙盒 scope 挂在会话上（长生命周期），没有"run 结束释放"的时机，
        // 只能按空闲时长回收，否则用过沙盒的会话会永久占着一个容器。
        // 阈值 sandbox.idleReleaseMinutes（0=不回收）。
        // 节拍不进「清理共用节拍」那一族：容器空闲回收要的是「用过就很快还」，跟着每日节拍走会让
        // 一个空容器再多占一整天。这里同样不做成参数（内置节拍、defaults-only），界面本来就改不动。
        // provider 不可达/未配置 token 时 releaseIdle 内部按失败计数并摘除缓存条目，不会拖垮节拍线程。
        // 返回实际回收数：无事可收不落执行日志。
        registry.registerWork(new TaskDef("沙盒空闲回收", "回收空闲超过 sandbox.idleReleaseMinutes 的会话沙盒容器（0=不回收）",
                null,   // 内置节拍：不做成参数
                () -> ConfigDefaults.SANDBOX_CLEANUP_INTERVAL_MS,
                () -> false),
                () -> cleanup.sandboxService.releaseIdle());

        // 聊天档宿主临时目录的过期清理随「临时件清理」组执行（聊天档不建容器，但每会话仍落一个
        // 本地目录，按 cleanup.tempFileRetentionDays 删过期目录，否则会随会话数无限增长）。
    }

    private void registerWorkflowTasks(ScheduleTaskRegistry registry) {
        // 长任务接续：进程停过之后，把「发出去了却再没有过回答」的那一轮按中断收口（半程正文留下 + 提示发「继续」）。
        // 边界：框架的排队任务只覆盖「还没启动的 submit」，跑到一半被硬杀的轮不在里面，
        // 所以这里做的是如实收口、不是自动续跑——想让它接着跑，用户发一句「继续」即可。
        // 内置节拍 2 分钟（不可暂停：停掉等于让中断的轮永远停在「只有问题没有回答」那一行）；
        // 窗口 chat.turnResumeWindowMinutes 见任务参数表。
        // 返回交回引擎的条数：没有孤儿轮就不落执行日志（每 10 分钟一行心跳会把日志刷满）。
        registry.registerWork(new TaskSpec(
                "长任务接续扫描",
                "把「发出去却再没有过回答」的轮按中断收口（留下已生成的部分并提示发「继续」；窗口 chat.turnResumeWindowMinutes）",
                null,   // 内置节拍：不做成参数（下面是它真正的家）
                () -> TURN_RESUME_SCAN_INTERVAL_MS,
                () -> true,
                () -> ops.orphanTurnRunner.sweep(),
                "暂停后：部署或崩溃打断的那一轮会一直停在「只有问题、没有回答」那一行——既不收口，也不会提示发「继续」。"));
    }

    private void registerWorkflowAndWebhookTasks(ScheduleTaskRegistry registry) {
        // 工作流人工审核超时回收：挂起超过节点 timeoutSeconds 的 run落 timeout 终态（审核是人在回路，无自动恢复语义）
        // 内置节拍 60s（不可暂停）。
        // ⚠ 暂停代价：挂起不批的 run 永远停在 waiting_approval——不占执行线程（挂起时线程已释放），
        //   但运行记录不落终态、审批卡片持续等待，且清理任务显式排除该状态（不会被保留期回收）
        // 返回回收数：无超时挂起不落执行日志。
        registry.registerWork(new TaskSpec(
"工作流审批超时回收",
"把挂起超过节点 timeoutSeconds 的人工审核 run 落 timeout 终态（⚠ 暂停后挂起的 run 将一直停在「待审核」不收口）",
null,
// 内置节拍：不做成参数（下面是它真正的家）
                () -> WF_APPROVAL_REAP_INTERVAL_MS,
() -> false,
                () -> cleanup.workflowService.reapApprovalTimeouts(),
                "挂起不审批的运行将永远停在「待审核」：不占用执行线程（挂起时线程已释放），但运行记录不落终态、审批卡片持续等待，"
                        + "且记录清理任务显式排除该状态（不会被保留期回收）。仅在确实需要超长人工审批窗口时才暂停。"));
    }

    private void registerTraceTasks(ScheduleTaskRegistry registry) {
        // 工作流定时触发：扫描到期的启用定时工作流，派发已发布版本运行（内置节拍 30s；停用请下线工作流本身的定时设置）。
        // 与定时智能体任务同一范式：先推进 next_run_at 再异步派发，防同轮重复触发；只跑已发布版本，失败自动重试 1 次。
        // 返回本轮派发数：空跑（无到期工作流）不落执行日志。
        registry.registerWork(new TaskDef("工作流定时触发", "扫描到期的定时工作流并派发已发布版本运行（定时只跑已发布版本）",
                null,   // 内置节拍：不做成参数（下面是它真正的家）
                () -> WF_SCHEDULE_SCAN_INTERVAL_MS,
                () -> false),
                () -> cleanup.workflowService.tickSchedules());

        // 智能体轮终 webhook 重试：扫描到期的 pending 投递行补发（固定 60s 间隔、共 4 次，
        // 耗尽置 exhausted 并通知智能体主人）。每次出站先落行再发，进程死在投递中途也由这里补发
        // ——至少一次语义的兜底半边（首发半边在 AgentWebhookService.deliver）。
        registry.registerWork(new TaskDef("智能体回调重试", "扫描到期的轮终 webhook 投递行并按固定间隔补发，耗尽后通知归属人",
                null,   // 内置节拍：不做成参数（重试次数与间隔在 AgentWebhookService.RETRY_MAX / RETRY_INTERVAL_MS）
                () -> 60_000,
                () -> false),
                () -> ops.agentWebhookService.sweepRetry());

        // 文档解析完成事件补投：outbox 持久化行到期未投递时由这里补发（进程中断/投递失败兜底）。
        registry.registerWork(new TaskDef("文档索引事件补投", "补投文档解析完成事件（kb.docIndexed）的到期 pending 行",
                null,
                () -> 30_000,
                () -> false),
                () -> ops.docIndexedOutboxService.dispatchDue());

        // Trace 线上采样：差评必采 + 无引用/随机按配置数量入池（间隔 trace.samplingIntervalMs，默认每日；≤0 暂停）。
        // uk_qalog 唯一键兜底幂等，重复触发不产生重复样本
        registry.register(new TaskDef("Trace 线上采样", "线上对话按规则入采样池（差评必采 + 无引用/随机），供标注回流评测集",
                "trace.samplingIntervalMs",
                () -> configService.getInt("trace.samplingIntervalMs", 86_400_000),
                () -> false),
                () -> ops.traceService.sampleDaily());
    }

    /**
     * 清理/回收类任务的共用节拍（{@code cleanup.intervalMs}）。
     *
     * <p>所有清理任务共用一个间隔键：界面上「暂停本任务」会连带暂停全部清理与回收任务——
     * 所以每个 A 类任务的暂停确认里都要写明这一点，别让人以为只停了一个。
     */
    private int cleanupIntervalMs() {
        return configService.getInt("cleanup.intervalMs", ConfigDefaults.CLEANUP_INTERVAL_MS);
    }

    // ==================== 保留期三档（原 14 个键收成的）====================
    // 分档判据不是"文件放哪儿"，而是"删错了能不能救回来"：
    //   临时件（附件/临时目录/外溢原文/执行日志/聊天图片）——多留几天只占磁盘，删早了也能忍；
    //   过程记录（会话/事件账本/访客/通知/运行记录/旧日志）——排障与回溯的现场；
    //   用户资产（产物/会话归档）——删了用户真的找不回来，所以默认最长。
    // 审计保留期单列，固定 365 天：合规留存的口径由制度定，不与这三档共用一个旋钮。

    /** 临时件保留天数（≤0 = 不清理） */
    private int tempFileRetentionDays() {
        return configService.getInt("cleanup.tempFileRetentionDays",
                ConfigDefaults.CLEANUP_TEMP_FILE_RETENTION_DAYS);
    }

    /** 过程记录保留天数（≤0 = 不清理） */
    private int recordRetentionDays() {
        return configService.getInt("cleanup.recordRetentionDays",
                ConfigDefaults.CLEANUP_RECORD_RETENTION_DAYS);
    }

    /** 用户资产保留天数（≤0 = 不清理） */
    private int assetRetentionDays() {
        return configService.getInt("cleanup.assetRetentionDays",
                ConfigDefaults.CLEANUP_ASSET_RETENTION_DAYS);
    }

    /**
     * 保留期清理组的执行器：逐项执行并累计处理量，单项失败只记录不阻断同组其余项——
     * 清理项彼此独立（不同表 / 不同目录），一项的权限或连接问题不该让同组其它数据继续涨。
     * 全部跑完后如有失败则上抛，任务行与执行日志照常变红——合并任务不能把失败一起藏掉。
     * <p>返回值约定：&gt;0 = 本轮处理量并计入日志；0 = 该子项无计数语义或本轮空跑。
     */
    private void runCleanupSteps(String group, Map<String, IntSupplier> steps) {
        List<String> counted = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        for (Map.Entry<String, IntSupplier> step : steps.entrySet()) {
            try {
                int n = step.getValue().getAsInt();
                if (n > 0){ counted.add(step.getKey() + " " + n); }
            } catch (Exception e) {
                String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                failed.add(step.getKey() + "（" + msg + "）");
                log.warn("[Schedule] 「{}」子项「{}」失败（其余项继续）: {}", group, step.getKey(), msg);
            }
        }
        if (!counted.isEmpty()) {
            log.info("[Schedule] 「{}」清理完成：{}", group, String.join("、", counted));
        }
        if (!failed.isEmpty()) {
            throw new IllegalStateException("部分子项失败（其余项已执行）：" + String.join("；", failed));
        }
    }
}
