package com.wenqu.ai.schedule;

import com.wenqu.ai.config.ConfigDefaults;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.config.ConfigSchemaService;
import com.wenqu.ai.model.ScheduleRunLog;
import com.wenqu.ai.mapper.ScheduleRunLogMapper;
import com.wenqu.ai.service.ArtifactService;
import com.wenqu.ai.service.ConfigService;
import com.wenqu.ai.vo.schedule.ScheduleTaskVo;
import com.wenqu.ai.vo.schedule.ScheduleTriggerVo;
import com.wenqu.ai.service.RetrievalEvalGovernanceService;
import com.wenqu.ai.service.SandboxService;
import com.wenqu.ai.service.WorkflowService;
import com.wenqu.ai.service.ScheduledJobService;
import com.wenqu.ai.service.DocumentService;
import com.wenqu.ai.service.SessionService;
import com.wenqu.ai.service.UserImageService;
import com.wenqu.ai.thread.ThreadPoolManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;
import com.wenqu.ai.service.webhook.AgentWebhookService;
import com.wenqu.ai.service.AuditService;
import com.wenqu.ai.service.ChatUploadService;
import com.wenqu.ai.service.DashboardService;
import com.wenqu.ai.agentx.JournalRotation;
import com.wenqu.ai.service.MarketService;
import com.wenqu.ai.service.NotificationService;
import com.wenqu.ai.service.OpsCheckupService;
import com.wenqu.ai.startup.OrphanTurnRunner;
import com.wenqu.ai.service.ParseQueueService;
import com.wenqu.ai.service.RetrievalEvalRunService;
import com.wenqu.ai.service.SessionEventService;
import com.wenqu.ai.agentx.SessionLogArchive;
import com.wenqu.ai.service.ToolSpillService;
import com.wenqu.ai.service.TraceService;

/**
 * 定时任务调度中心（工作区所有周期任务的统一注册与触发入口，新增定时任务在本类 start() 里加一行）。
 * <p>
 * - 调度：单 daemon 调度线程按固定节拍（10s）检查各任务"距上次运行是否已达间隔"——间隔每次实时读配置，
 *   改配置（含 ≤0 暂停）即时生效无需重启，精度为一个节拍；
 * - 执行：任务体统一提交 ThreadPoolManager 线程池，慢任务不占用调度线程；
 *   上一轮未结束则本轮跳过（防重叠），失败只告警下轮重试；
 * - 可观测：每个任务带一句话说明与间隔配置键，运行统计（上次结果/耗时/下次预期）留在内存，并支持手动触发一次。
 *   执行日志（{@code c_ai_schedule_run}，设置页「定时任务」面板查看）只记有信息量的执行——失败 /
 *   手动触发 / 有实质产出；高频扫描任务空跑不落行（见 {@link #registerWork}），防心跳把日志淹掉；
 * - 放在 ApplicationReadyEvent：晚于 SchemaMigrator/所有 @PostConstruct，配置与表结构就绪。
 * 多副本：各副本独立调度，任务体需自身幂等（现有任务均满足）。
 *
 * @author yuanke
 */
@Slf4j
@Component
public class ScheduleCenter {

    /** 调度节拍：触发精度上限（各任务间隔远大于此值，±10s 抖动可忽略） */
    private static final long TICK_MS = 10_000;
    /**
     * 间隔下限：与调度节拍同值（{@link #TICK_MS}），即"一个节拍"。
     * <p>节拍本身已经是天然且足够的打爆保护：调度线程 10s 才醒一次，
     * 任何任务都不可能跑得比一个节拍更密，所以下限对齐节拍即可，不需要额外抬到分钟级。
     * 该常量同时用于 {@link #tick()} 的触发判定与 {@link #snapshot()} 的下次预计，
     * 两处共用同一个值 ⇒ 界面显示的间隔与实际触发周期永远一致。
     */
    private static final long MIN_INTERVAL_MS = TICK_MS;
    /** 执行日志 error_msg 截断长度（与 c_ai_schedule_run.error_msg 列宽一致） */
    private static final int ERROR_MAX_LEN = 1000;
    /**
     * 任务体返回值哨兵：&lt;0 表示无「处理量」语义，每轮完成恒落执行日志
     * （register 的 Runnable 任务体统一包装为该值；registerWork 返回负数同样按恒落处理，防误算漏记）。
     */
    private static final int ALWAYS_LOG = -1;

    /**
     * 以下是扫描器的内置节拍，不做成配置项：它们决定的是「机器多久看一次有没有活」，
     * 不是「管理员希望某件事多久发生一次」。改成参数后每次都要有人猜一个数，
     * 猜小了白烧 CPU、猜大了任务看起来像没在工作，两种都只会在事后被发现。
     * 需要停某个扫描器，请把对应任务的间隔配成 ≤0，或关掉它所属的业务开关。
     */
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

    private final List<PeriodicTask> tasks = new ArrayList<>();
    private final ConfigService configService;
    private final AuditService auditService;
    private final ConfigSchemaService configSchemaService;
    private final UserImageService userImageService;
    private final RetrievalEvalRunService retrievalEvalRunService;
    private final RetrievalEvalGovernanceService retrievalEvalGovernanceService;
    private final SessionService sessionService;
    private final ArtifactService artifactService;
    /** 会话事件账本的超期清理（挂在「过期会话/消息清理」同一周期上） */
    private final SessionEventService sessionEventService;
    private final ScheduledJobService scheduledJobService;
    private final SandboxService sandboxService;
    private final DocumentService documentService;
    private final WorkflowService workflowService;
    private final TraceService traceService;
    private final ParseQueueService parseQueueService;
    private final ChatUploadService chatUploadService;
    /** 工具大输出外溢原文的超期清理（磁盘侧文件，与聊天附件同一棵 data 目录树） */
    private final ToolSpillService toolSpillService;
    private final NotificationService notificationService;
    /** 框架会话事件日志归档的超期清理（文件在归档目录，与产物/外溢原文同一口径） */
    private final SessionLogArchive sessionLogArchive;
    /** 会话事件日志换代：搬走的旧代次落在 rotated/ 下，不清理就随轮转次数无限增长。 */
    private final JournalRotation journalRotation;
    /** 进程中断后没人跑完的轮（孤儿轮）扫回来接续 */
    private final OrphanTurnRunner orphanTurnRunner;
    private final ScheduleRunLogMapper scheduleRunLogMapper;
    /** 系统巡检：自动体检 + 历史报告清理（报告落库后由这里驱动） */
    private final OpsCheckupService opsCheckupService;
    private final AgentWebhookService agentWebhookService;
    /** 数据看板：阈值告警与周报（P2 运营增强，只读聚合 + 站内通知） */
    private final DashboardService dashboardService;
    /** 市场安装流水清理（固定保留 180 天） */
    private final MarketService marketService;

    /** 仅负责计时（daemon，随 JVM 退出），任务体都在 ThreadPoolManager 里跑 */
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "ai-schedule");
        t.setDaemon(true);
        return t;
    });

    public ScheduleCenter(ConfigService configService, ConfigSchemaService configSchemaService,
                          com.wenqu.ai.service.AuditService auditService,
                          UserImageService userImageService,
                          com.wenqu.ai.service.RetrievalEvalRunService retrievalEvalRunService,
                          RetrievalEvalGovernanceService retrievalEvalGovernanceService,
                          SessionService sessionService, ArtifactService artifactService,
                          com.wenqu.ai.service.SessionEventService sessionEventService,
                          ScheduledJobService scheduledJobService,
                          SandboxService sandboxService,
                          DocumentService documentService,
                          WorkflowService workflowService,
                          com.wenqu.ai.service.TraceService traceService,
                          com.wenqu.ai.service.ParseQueueService parseQueueService,
                          com.wenqu.ai.service.ChatUploadService chatUploadService,
                          com.wenqu.ai.service.ToolSpillService toolSpillService,
                          com.wenqu.ai.service.NotificationService notificationService,
                          com.wenqu.ai.agentx.SessionLogArchive sessionLogArchive,
                          com.wenqu.ai.agentx.JournalRotation journalRotation,
                          com.wenqu.ai.startup.OrphanTurnRunner orphanTurnRunner,
                          ScheduleRunLogMapper scheduleRunLogMapper,
                          com.wenqu.ai.service.OpsCheckupService opsCheckupService,
                          com.wenqu.ai.service.webhook.AgentWebhookService agentWebhookService,
                          com.wenqu.ai.service.DashboardService dashboardService,
                          com.wenqu.ai.service.MarketService marketService) {
        this.configService = configService;
        this.configSchemaService = configSchemaService;
        this.userImageService = userImageService;
        this.retrievalEvalRunService = retrievalEvalRunService;
        this.retrievalEvalGovernanceService = retrievalEvalGovernanceService;
        this.sessionService = sessionService;
        this.artifactService = artifactService;
        this.sessionEventService = sessionEventService;
        this.scheduledJobService = scheduledJobService;
        this.sandboxService = sandboxService;
        this.documentService = documentService;
        this.workflowService = workflowService;
        this.traceService = traceService;
        this.parseQueueService = parseQueueService;
        this.chatUploadService = chatUploadService;
        this.toolSpillService = toolSpillService;
        this.notificationService = notificationService;
        this.sessionLogArchive = sessionLogArchive;
        this.journalRotation = journalRotation;
        this.orphanTurnRunner = orphanTurnRunner;
        this.scheduleRunLogMapper = scheduleRunLogMapper;
        this.opsCheckupService = opsCheckupService;
        this.agentWebhookService = agentWebhookService;
        this.dashboardService = dashboardService;
        this.marketService = marketService;
        this.auditService = auditService;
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

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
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

        // 临时件：聊天图片（data/images/chat）、聊天附件（chat-uploads）、工具大输出外溢原文
        //（「查看完整输出」读回的副本）、调度执行日志、聊天档宿主临时目录。
        // 多留几天只占磁盘、删早了也能忍——五类同属临时件档，共用同一个保留期键。
        register("临时件清理", "删除超过 cleanup.tempFileRetentionDays 的聊天图片/附件、工具外溢原文、调度执行日志与聊天档临时目录（≤0 = 不清理）",
                "cleanup.intervalMs",
                this::cleanupIntervalMs,
                () -> false,
                () -> {
                    int days = tempFileRetentionDays();
                    if (days <= 0){ return; }// ≤0 = 不清理（负值传给按时间戳比的清理方法会变成「全删」）// ≤0 = 不清理（负值传给按时间戳比的清理方法会变成「全删」）
                    Map<String, IntSupplier> steps = new LinkedHashMap<>();
                    steps.put("聊天图片", () -> {
                        userImageService.cleanupChatImages(days * 24L * 3600_000L);
                        return 0;
                    });
                    steps.put("聊天附件", chatUploadService::cleanupExpired);
                    steps.put("工具外溢原文", toolSpillService::purgeExpired);
                    steps.put("调度执行日志", () -> purgeRunLogs(days));
                    steps.put("聊天档临时目录", sandboxService::cleanupChatScratch);
                    runCleanupSteps("临时件清理", steps);
                });

        // 过程记录：排障与回溯的现场——超保留期的已软删会话/消息/已停用分享、闲置超期的访客会话
        //（分享页与 MCP 端点产生的会话没有主人会去删）、会话事件账本、站内通知、工作流运行记录
        //（挂起审批的 run 排除）、巡检历史报告、定时任务执行记录（每任务另保最近 100 条，结果会话不删）。
        // 多数项走 cleanup.recordRetentionDays；巡检报告与定时执行记录各走自己的保留期键，
        // 所以这里不按 record 的 ≤0 短路整组——「永久保留过程记录」不该顺带停掉另外两项。
        register("过程记录清理", "删除超过保留期的会话/消息/停用分享、访客会话、会话事件账本、站内通知、工作流运行记录、"
                        + "巡检报告与定时任务执行记录（cleanup.recordRetentionDays 为主，巡检与定时执行记录各走自己的保留期键）",
                "cleanup.intervalMs",
                this::cleanupIntervalMs,
                () -> false,
                () -> {
                    int days = recordRetentionDays();
                    int opsDays = configService.getInt("ops.checkupRetentionDays",
                            ConfigDefaults.OPS_CHECKUP_RETENTION_DAYS);
                    Map<String, IntSupplier> steps = new LinkedHashMap<>();
                    steps.put("会话/消息/分享", () -> {
                        sessionService.purgeExpired(days);
                        return 0;
                    });
                    steps.put("访客会话", () -> sessionService.purgeStaleVisitorSessions(days));
                    steps.put("会话事件账本", () -> sessionEventService.purgeExpired(days));
                    steps.put("站内通知", () -> notificationService.cleanupExpired(days));
                    // cleanupExpiredRuns 不自己兜 ≤0（负天数会算成未来时刻＝全删），这里必须先守住
                    steps.put("工作流运行记录", () -> days <= 0 ? 0 : workflowService.cleanupExpiredRuns(days));
                    steps.put("巡检报告", () -> opsCheckupService.purgeExpired(opsDays));
                    steps.put("定时任务执行记录", scheduledJobService::purgeRuns);
                    runCleanupSteps("过程记录清理", steps);
                });

        // 用户资产：产物（按用户归属持久化）与框架会话事件日志归档（按会话摊在磁盘上的份份 JSONL），
        // 外加换代搬走的旧代次（rotated/ 下，随「会话数 × 换代次数」增长，比归档涨得更快）。
        // 归档与产物删了用户真的找不回来，所以归最长的一档；旧代次属过程记录档，各自 ≤0 = 不清理。
        register("用户资产清理", "删除超过保留期的产物、会话日志归档文件与换代搬走的旧日志目录（产物/归档 cleanup.assetRetentionDays、"
                        + "旧代次 cleanup.recordRetentionDays，≤0 = 不清理）",
                "cleanup.intervalMs",
                this::cleanupIntervalMs,
                () -> false,
                () -> {
                    Map<String, IntSupplier> steps = new LinkedHashMap<>();
                    steps.put("产物", () -> artifactService.cleanupExpired(assetRetentionDays()));
                    steps.put("会话日志归档", sessionLogArchive::cleanupExpired);
                    steps.put("换代旧日志", () -> {
                        journalRotation.cleanupRotated();
                        return 0;
                    });
                    runCleanupSteps("用户资产清理", steps);
                });

        // 合规留存：审计事件固定 365 天、市场安装流水固定 180 天——口径由制度定，不与三档共用旋钮。
        // 合规要的是「留够」而不是「永不清」，清理动作固定跑：不跑就等于表无限长，最后没人敢查。
        register("合规留存清理", "删除超过固定保留期的统一审计事件（365 天）与市场安装流水（180 天），口径固定不做成参数",
                "cleanup.intervalMs",
                this::cleanupIntervalMs,
                () -> false,
                () -> {
                    Map<String, IntSupplier> steps = new LinkedHashMap<>();
                    steps.put("审计事件", auditService::purgeExpired);
                    steps.put("市场安装流水", () -> {
                        marketService.cleanupInstallLogs();
                        return 0;
                    });
                    runCleanupSteps("合规留存清理", steps);
                });

        // 系统巡检：后台按配置节拍跑一次（逐租户绑定，登录安全态势才看得到各租户的锁定账号）。
        // 报告落库后，趋势、历史与 fail 告警都从这里长出来；手动「立即巡检」不受这个间隔影响。
        register("系统巡检", "按配置节拍对运行状态做一次全面体检，报告落库；fail 时给管理员发站内通知（间隔 ops.checkupIntervalMs，≤0=暂停自动巡检）",
                "ops.checkupIntervalMs",
                () -> configService.getInt("ops.checkupIntervalMs", ConfigDefaults.OPS_CHECKUP_INTERVAL_MS),
                () -> false,
                () -> opsCheckupService.runScheduled());

        // 检索质量自动体检：按线上参数跑评估集并与上期对比（间隔 eval.autoIntervalMs，默认每日；≤0 停用）。
        // 评估集为空自动跳过并记录（生成评估集后无需重启即生效）；下滑结论落在 eval.lastReport 供看板红绿灯
        register("检索评估自动体检", "按线上参数跑检索评估集并与上期对比，结论落 eval.lastReport 供看板红绿灯（评估集为空自动跳过）",
                "eval.autoIntervalMs",
                () -> configService.getInt("eval.autoIntervalMs", 86_400_000),
                () -> false,
                () -> retrievalEvalRunService.runScheduledCheck());

        // 检索评估标签治理：月度扫描失效 gold / 弱监督未确认 / 无答案误答（间隔 eval.governanceIntervalMs，≤0=暂停）。
        // 只发现不自动改标签——自动改标签会把评估尺子本身改坏；结果落 c_ai_retrieval_eval_governance 供质量页处理。
        register("检索评估标签治理", "月度扫描失效 gold、弱监督未确认、无答案误答，结果落标签治理清单（间隔 eval.governanceIntervalMs，≤0=暂停）",
                "eval.governanceIntervalMs",
                () -> configService.getLong("eval.governanceIntervalMs", 2_592_000_000L),
                () -> false,
                () -> retrievalEvalGovernanceService.scan(null, "scheduler"));

        // 数据看板阈值告警：无命中率 / 满意率越过阈值时给管理员发站内通知（同类未读合并，不刷屏）。
        // 间隔可配（dashboard.alertIntervalMs，默认 6 小时；≤0=暂停），阈值见 dashboard.noHitAlertRate / likeAlertRate
        register("数据看板阈值告警", "近 7 天无命中率或满意率越过阈值时给管理员发站内通知（间隔 dashboard.alertIntervalMs，≤0=暂停）",
                "dashboard.alertIntervalMs",
                () -> configService.getInt("dashboard.alertIntervalMs", ConfigDefaults.DASHBOARD_ALERT_INTERVAL_MS),
                () -> false,
                () -> dashboardService.checkAlertsAndNotify());
        // 数据看板周报：每周一一份「健康度 + 待办」摘要。任务按日检查、只在周一且当天未发时发送，
        // 避免「重启后周期漂移」把周报发到周三；间隔 dashboard.weeklyReportIntervalMs（≤0=暂停）
        register("数据看板周报", "每周一给管理员发一份健康度与待办闭环摘要（每天检查一次；dashboard.weeklyReportIntervalMs≤0=暂停）",
                "dashboard.weeklyReportIntervalMs",
                () -> configService.getInt("dashboard.weeklyReportIntervalMs",
                        ConfigDefaults.DASHBOARD_WEEKLY_INTERVAL_MS),
                () -> true,   // 启动即检查一次：周一重启也能补上当天周报
                () -> dashboardService.sendWeeklyReportIfDue());
        // 配置缓存兜底刷新：Redis 订阅断线期间错过的变更由周期全量重读补齐（内置节拍 5 分钟）。
        // 不做成参数：正常路径走广播即时生效，这个补偿轮没有「调快一点」的收益，暂停它只在订阅
        // 恰好断线时才有代价——把它做成可暂停的旋钮，等于给运维留一个能安静关掉自愈的开关。
        register("配置缓存兜底刷新", "Redis 订阅断线期间错过的配置变更由周期全量重读补齐（内置节拍 5 分钟，不可暂停）",
                null,   // 内置节拍：不做成参数（下面是它真正的家）
                () -> CONFIG_RELOAD_INTERVAL_MS,
                () -> false,
                () -> configService.reload());
        // 定时执行智能体：扫描到期的用户任务并派发（内置节拍 30s）。
        // 任务体只做"扫描 + 投递到线程池"，实际执行在别的池线程里跑，所以不会被几十秒的长任务拖住。
        // 返回本轮派发数——空跑（无到期任务）不落执行日志。
        registerWork("定时智能体任务", "扫描到期的用户定时任务并派发执行",
                null,   // 内置节拍：不做成参数（下面是它真正的家）
                () -> SCHEDULED_SCAN_INTERVAL_MS,
                () -> false,
                () -> scheduledJobService.tick());

        // 文档解析队列扫描：把 c_ai_parse_task 里到期的任务抢占后投给 worker 池执行（内置节拍 5s，不可暂停）。
        // 上传/重解析只往这张表登记一行，解析全靠这里的扫描器推动——批量上传不会因为"队列内存溢出/满"丢任务。
        // 返回本轮抢占数：空跑（无到期任务）不落执行日志；扫描失败上抛落失败行（scan 内部不再吞异常）。
        registerWork(new TaskSpec(
                "文档解析队列扫描",
                "把 c_ai_parse_task 里到期的解析任务抢占后投给 worker 池执行（上传/重解析全靠它推动）",
                null,   // 内置节拍：不做成参数（下面是它真正的家）
                () -> PARSE_QUEUE_SCAN_INTERVAL_MS,
                () -> false,
                () -> parseQueueService.scan(),
                "暂停后：上传与「重新解析」只往队列登记一行，没有扫描器推动——文档会一直停在「排队中/解析中」不再变化，"
                        + "界面上看不出是卡住还是在跑；把间隔改回正数即自动继续，已登记的任务不丢。"));
        // 网页源定时刷新：扫描到期且开启自动刷新的 url 文档，重新抓网+同名替换重建（内置节拍 60s）。
        // 复用 importFromUrl 全套入库链路，next_refresh_at 推进保证单实例不重复触发；刷新失败 fail-loud 不中断其他文档。
        // 返回本轮处理数（含刷失败的文档，逐文档失败不使任务行变红）：空跑（无到期文档）不落执行日志。
        registerWork("网页源定时刷新", "扫描到期且开启自动刷新的 url 文档，重新抓网+同名替换重建",
                null,   // 内置节拍：不做成参数（下面是它真正的家）
                () -> WEB_REFRESH_SCAN_INTERVAL_MS,
                () -> false,
                () -> documentService.refreshDueWebSources());

        // 沙盒空闲回收：本工程沙盒 scope 挂在会话上（长生命周期），没有"run 结束释放"的时机，
        // 只能按空闲时长回收，否则用过沙盒的会话会永久占着一个容器。
        // 阈值 sandbox.idleReleaseMinutes（0=不回收）。
        // 节拍不进「清理共用节拍」那一族：容器空闲回收要的是「用过就很快还」，跟着每日节拍走会让
        // 一个空容器再多占一整天。这里同样不做成参数（内置节拍、defaults-only），界面本来就改不动。
        // provider 不可达/未配置 token 时 releaseIdle 内部按失败计数并摘除缓存条目，不会拖垮节拍线程。
        // 返回实际回收数：无事可收不落执行日志。
        registerWork("沙盒空闲回收", "回收空闲超过 sandbox.idleReleaseMinutes 的会话沙盒容器（0=不回收）",
                null,   // 内置节拍：不做成参数
                () -> ConfigDefaults.SANDBOX_CLEANUP_INTERVAL_MS,
                () -> false,
                () -> sandboxService.releaseIdle());

        // 聊天档宿主临时目录的过期清理随「临时件清理」组执行（聊天档不建容器，但每会话仍落一个
        // 本地目录，按 cleanup.tempFileRetentionDays 删过期目录，否则会随会话数无限增长）。

        // 长任务接续：进程停过之后，把「发出去了却再没有过回答」的那一轮按中断收口（半程正文留下 + 提示发「继续」）。
        // 边界：框架的排队任务只覆盖「还没启动的 submit」，跑到一半被硬杀的轮不在里面，
        // 所以这里做的是如实收口、不是自动续跑——想让它接着跑，用户发一句「继续」即可。
        // 内置节拍 2 分钟（不可暂停：停掉等于让中断的轮永远停在「只有问题没有回答」那一行）；
        // 窗口 chat.turnResumeWindowMinutes 见任务参数表。
        // 返回交回引擎的条数：没有孤儿轮就不落执行日志（每 10 分钟一行心跳会把日志刷满）。
        registerWork(new TaskSpec(
                "长任务接续扫描",
                "把「发出去却再没有过回答」的轮按中断收口（留下已生成的部分并提示发「继续」；窗口 chat.turnResumeWindowMinutes）",
                null,   // 内置节拍：不做成参数（下面是它真正的家）
                () -> TURN_RESUME_SCAN_INTERVAL_MS,
                () -> true,
                () -> orphanTurnRunner.sweep(),
                "暂停后：部署或崩溃打断的那一轮会一直停在「只有问题、没有回答」那一行——既不收口，也不会提示发「继续」。"));

        // 工作流人工审核超时回收：挂起超过节点 timeoutSeconds 的 run落 timeout 终态（审核是人在回路，无自动恢复语义）
        // 内置节拍 60s（不可暂停）。
        // ⚠ 暂停代价：挂起不批的 run 永远停在 waiting_approval——不占执行线程（挂起时线程已释放），
        //   但运行记录不落终态、审批卡片持续等待，且清理任务显式排除该状态（不会被保留期回收）
        // 返回回收数：无超时挂起不落执行日志。
        registerWork(new TaskSpec(
"工作流审批超时回收",
"把挂起超过节点 timeoutSeconds 的人工审核 run 落 timeout 终态（⚠ 暂停后挂起的 run 将一直停在「待审核」不收口）",
null,
// 内置节拍：不做成参数（下面是它真正的家）
                () -> WF_APPROVAL_REAP_INTERVAL_MS,
() -> false,
                () -> workflowService.reapApprovalTimeouts(),
                "挂起不审批的运行将永远停在「待审核」：不占用执行线程（挂起时线程已释放），但运行记录不落终态、审批卡片持续等待，"
                        + "且记录清理任务显式排除该状态（不会被保留期回收）。仅在确实需要超长人工审批窗口时才暂停。"));

        // 工作流定时触发：扫描到期的启用定时工作流，派发已发布版本运行（内置节拍 30s；停用请下线工作流本身的定时设置）。
        // 与定时智能体任务同一范式：先推进 next_run_at 再异步派发，防同轮重复触发；只跑已发布版本，失败自动重试 1 次。
        // 返回本轮派发数：空跑（无到期工作流）不落执行日志。
        registerWork("工作流定时触发", "扫描到期的定时工作流并派发已发布版本运行（定时只跑已发布版本）",
                null,   // 内置节拍：不做成参数（下面是它真正的家）
                () -> WF_SCHEDULE_SCAN_INTERVAL_MS,
                () -> false,
                () -> workflowService.tickSchedules());

        // 智能体轮终 webhook 重试：扫描到期的 pending 投递行补发（固定 60s 间隔、共 4 次，
        // 耗尽置 exhausted 并通知智能体主人）。每次出站先落行再发，进程死在投递中途也由这里补发
        // ——至少一次语义的兜底半边（首发半边在 AgentWebhookService.deliver）。
        registerWork("智能体回调重试", "扫描到期的轮终 webhook 投递行并按固定间隔补发，耗尽后通知归属人",
                null,   // 内置节拍：不做成参数（重试次数与间隔在 AgentWebhookService.RETRY_MAX / RETRY_INTERVAL_MS）
                () -> 60_000,
                () -> false,
                () -> agentWebhookService.sweepRetry());

        // Trace 线上采样：差评必采 + 无引用/随机按配置数量入池（间隔 trace.samplingIntervalMs，默认每日；≤0 暂停）。
        // uk_qalog 唯一键兜底幂等，重复触发不产生重复样本
        register("Trace 线上采样", "线上对话按规则入采样池（差评必采 + 无引用/随机），供标注回流评测集",
                "trace.samplingIntervalMs",
                () -> configService.getInt("trace.samplingIntervalMs", 86_400_000),
                () -> false,
                () -> traceService.sampleDaily());

        long now = System.currentTimeMillis();
        verifyTaskParams();
        for (PeriodicTask task : tasks) {
            if (task.runOnStartup.getAsBoolean()) {
                fire(task, "startup");
            } else {
                task.lastRunAt = now; // 未跑首轮：以启动时刻为锚点，等满一个间隔再触发
            }
        }
        // 节拍循环必须整体 try-catch：ScheduledExecutorService 的任务抛异常会静默取消后续调度
        scheduler.scheduleWithFixedDelay(this::tick, TICK_MS, TICK_MS, TimeUnit.MILLISECONDS);
        log.info("[Schedule] 定时任务调度已启动（节拍 {}s）：{}", TICK_MS / 1000,
                tasks.stream().map(t -> t.name).collect(Collectors.joining("、")));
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

    /** 周期任务注册信息包：描述三元组 + 节拍/启动行为 + 任务体 + 暂停代价。 */
    private record TaskSpec(String name, String desc, String configKey, LongSupplier intervalMs,
                            BooleanSupplier runOnStartup, IntSupplier body, String pauseRisk) {
        /** 空跑恒记型任务体包装（Runnable → 恒落行的 IntSupplier）。 */
        static TaskSpec ofRun(String name, String desc, String configKey, LongSupplier intervalMs,
                              BooleanSupplier runOnStartup, Runnable body, String pauseRisk) {
            IntSupplier alwaysLog = () -> {
                body.run();
                return ALWAYS_LOG;
            };
            return new TaskSpec(name, desc, configKey, intervalMs, runOnStartup, alwaysLog, pauseRisk);
        }
    }

    private void register(String name, String desc, String configKey,
                          LongSupplier intervalMs, BooleanSupplier runOnStartup, Runnable body) {
        register(new TaskSpec(name, desc, configKey, intervalMs, runOnStartup, null, null), body);
    }

    /**
     * 注册「空跑不记」型周期任务（高频扫描类，如解析队列 10s 级扫描）：任务体返回本轮处理量，
     * 成功且处理量为 0 且非手动触发时不落执行日志——这类任务空跑占日志九成以上，会把失败与
     * 有效执行淹掉；失败、手动触发、有处理量照常落行。运行统计（内存）与 {@link #register} 一致。
     * <p>任务体返回 0 = 本轮空跑（免记）；返回 &gt;0 = 处理量；返回负数同样恒落行（见 {@link #ALWAYS_LOG}）。
     */
    private void registerWork(String name, String desc, String configKey,
                              LongSupplier intervalMs, BooleanSupplier runOnStartup, IntSupplier body) {
        registerWork(new TaskSpec(name, desc, configKey, intervalMs, runOnStartup, body, null));
    }

    /**
     * 注册周期任务，{@code pauseRisk} 为暂停该任务的代价说明（null=无特别代价）。
     * <p>暂停本身只是「间隔写 0」，没有技术阻力；但个别任务停掉后会留下不易察觉的副作用
     * （如挂起的工作流永不落终态、Redis 断线期间配置变更静默丢失）。这类任务的注册处显式给出
     * 一句话代价，经 {@link #snapshot()} 下发给设置页，在暂停确认弹窗里展示——避免管理员
     * 在不知情的情况下关掉自愈机制。
     * <p>该任务的专属可调参数不在这里传，而是按任务名从 {@link #TASK_PARAMS} 取——
     * 17 处注册点各写一遍参数清单，必然出现「改了 A 任务漏改 B 任务」的漂移；
     * 集中在一张表里，且 {@link #start()} 启动时校验表与注册任务名一一对应。
     */
    private void register(TaskSpec spec, Runnable body) {
        IntSupplier alwaysLog = () -> {
            body.run();
            return ALWAYS_LOG;
        };
        tasks.add(new PeriodicTask(spec.name(), spec.desc(), spec.configKey(), spec.intervalMs(),
                spec.runOnStartup(), alwaysLog, spec.pauseRisk(),
                TASK_PARAMS.getOrDefault(spec.name(), List.of())));
    }

    /** {@link #registerWork} 的带暂停代价版本（pauseRisk 语义见同名参数处） */
    private void registerWork(TaskSpec spec) {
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
     * 键名写错不会有任何症状（快照里被 isEditable 滤掉＝界面少一项），故 {@link #start()} 启动时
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

    /** 停机：先停节拍调度（不再触发新任务），池内在跑任务由 ThreadPoolManager 优雅停机收尾 */
    @jakarta.annotation.PreDestroy
    void shutdown() {
        scheduler.shutdownNow();
    }

    /**
     * 启动自检：{@link #TASK_PARAMS} 的表名必须与实际注册的任务名一一对应，且其中每个键
     * 都必须在 config-schema.json 里可编辑。两类写错（任务改名 / 键名拼错）都不会抛异常，
     * 只表现为设置页少显示一个旋钮——属于最难自查的静默失效，故启动即告警。
     */
    private void verifyTaskParams() {
        Set<String> registered = tasks.stream().map(t -> t.name).collect(Collectors.toSet());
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

    private void tick() {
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
    private void fire(PeriodicTask task, String trigger) {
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
        // ---- 执行日志落库（只落完成态，一次 insert；失败不影响任务本身，仅告警）----
        // 空跑不记：处理量=0 的成功自动轮（如解析队列扫描没抢到任务）不落行——10s 级任务空跑
        // 日积上万行会把失败/有效执行淹掉；手动触发必落（用户点了要看反馈），失败必落（error 上方已判）。
        boolean idleNoop = success && processed == 0 && !"manual".equals(task.lastTrigger);
        if (!idleNoop) {
            insertRunLog(task.name, task.lastTrigger, success, error, durationMs, startMs);
        }
    }

    private void insertRunLog(String taskName, String trigger, boolean success, String error, long durationMs,
        long startMs) {
        try {
            ScheduleRunLog row = new ScheduleRunLog();
            row.setId(UUID.randomUUID().toString());
            row.setTaskName(taskName);
            row.setTriggerType(trigger);
            row.setSuccess(success ? 1 : 0);
            row.setErrorMsg(error == null ? null
                    : (error.length() <= ERROR_MAX_LEN ? error : error.substring(0, ERROR_MAX_LEN)));
            row.setDurationMs(durationMs);
            row.setStartedAt(LocalDateTime.ofInstant(Instant.ofEpochMilli(startMs), ZoneId.systemDefault()));
            row.setFinishedAt(LocalDateTime.now());
            scheduleRunLogMapper.insert(row);
        } catch (Exception e) {
            log.warn("[Schedule] 执行日志落库失败（不影响任务）: task={} err={}", taskName, e.getMessage());
        }
    }

    /** 执行日志超期物理清理（由「任务执行日志清理」任务周期调用；独立方法便于单测） */
    int purgeRunLogs(int retentionDays) {
        LocalDateTime before = LocalDateTime.now().minusDays(retentionDays);
        return scheduleRunLogMapper.delete(new LambdaQueryWrapper<ScheduleRunLog>()
                .lt(ScheduleRunLog::getStartedAt, before));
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

    /** 一个周期任务：间隔/启动首轮均为动态读取（每次触发前取值） */
    private static final class PeriodicTask {
        final String name;
        final String desc;
        /** 间隔配置键（null=内置节拍）；暂停/恢复=改这个键的值（0=暂停），键须在 config-schema.json */
        final String configKey;
        /** 暂停代价说明（null=无特别代价）；设置页暂停确认时展示 */
        final String pauseRisk;
        /** 该任务专属可调参数（见 {@link #REGISTER_TASK_PARAMS}）；设置页按任务归组展示 */
        final List<String> relatedKeys;
        final LongSupplier intervalMs;
        final BooleanSupplier runOnStartup;
        /** 任务体：返回值=本轮处理量——0=空跑（成功且非手动的自动轮不落日志）；&lt;0=恒落（{@link #ALWAYS_LOG}），&gt;0=有产出 */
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
}
