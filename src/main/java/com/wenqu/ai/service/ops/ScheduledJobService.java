package com.wenqu.ai.service.ops;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import jakarta.annotation.PreDestroy;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.AgentMapper;
import com.wenqu.ai.mapper.ScheduledJobMapper;
import com.wenqu.ai.mapper.ScheduledRunMapper;
import com.wenqu.ai.mapper.SessionMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.Notification;
import com.wenqu.ai.model.Project;
import com.wenqu.ai.model.ScheduledJob;
import com.wenqu.ai.model.ScheduledRun;
import com.wenqu.ai.service.agents.PlatformAgentLookup;
import com.wenqu.ai.service.chat.ChatService;
import com.wenqu.ai.service.chat.CollectingSseEmitter;
import com.wenqu.ai.service.chat.TurnSource;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.org.NotificationService;
import com.wenqu.ai.service.project.ProjectService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.thread.ThreadPoolManager;
import com.wenqu.ai.vo.schedule.ScheduledJobBriefVo;
import com.wenqu.ai.vo.schedule.ScheduledJobHealthVo;
import com.wenqu.ai.vo.schedule.ScheduledJobOverviewVo;
import com.wenqu.ai.vo.schedule.ScheduledJobVo;
import com.wenqu.ai.vo.schedule.ScheduledRunVo;
import lombok.extern.slf4j.Slf4j;

/**
 * 定时执行智能体：用户自建的计划任务，到点后用「智能体 + 提示词」跑一次完整问答。
 * <p>
 * <b>关键实现选择</b>：执行时复用 {@link ChatService#chat} 这条**网页问答同款流水线**，
 * 用 {@link CollectingSseEmitter} 把 SSE 事件收进内存（没有浏览器连着的场景），而不是另写
 * 一条"非流式问答"——后者必然慢慢与主链路出现行为差异（引用编号、配图、产物、深度思考、
 * 工具调用、子代理编排），这正是要避免的。因此需要一次问答的其它场景（评估回放、对外 API）
 * 也可以照这个模式复用。
 * <p>
 * <b>与平台版的差异</b>（照搬语义、按本工程改造，不是逐字对齐）：
 * <ul>
 *   <li>任务可挂工作区（{@code project_id}）：结果会话、产物与沙盒工作目录随之落进该工作区，
 *       工作区因此能「自己按时间干活」；工作区被归档时联动停用、恢复时按快照还原；</li>
 *   <li>去掉统一请求队列 + worker 派发，改为直接调问答链路（本工程没有那套队列）；</li>
 *   <li>去掉 tool_approval_mode（本工程没有工具审批机制）；</li>
 *   <li>cron 用 Spring 自带的 {@link CronExpression}（5 段），不引 croniter 依赖；</li>
 *   <li>结果会话**一个任务一个**（历史执行追加在里面），平台版是每轮新建会话——后者会把
 *       会话列表刷满，而"这个任务历史都跑了什么"恰恰需要连起来看。</li>
 * </ul>
 * 调度：由 {@link com.wenqu.ai.schedule.ScheduleCenter} 的节拍任务调用 {@link #tick()}；
 * 扫描时先推进 {@code next_run_at} 再执行 ⇒ 单实例下天然防同一轮重复触发。
 *
 * @author yuanke
 */
@Slf4j
@Service
public class ScheduledJobService {

    /** 缺省时区（cron 按它解释） */
    private static final String DEFAULT_ZONE = "Asia/Shanghai";
    /** 名称/提示词长度上限（与表列宽一致） */
    private static final int MAX_NAME = 100;
    private static final int MAX_PROMPT = 2000;
    /** 单次扫描最多触发的任务数（防一次积压把线程池打满） */
    private static final int SCAN_LIMIT = 20;
    /** run.answer 摘录长度（列表预览用） */
    private static final int ANSWER_PREVIEW = 1000;
    /** 单任务保留的执行记录条数（与保留天数共同生效） */
    private static final int RUN_KEEP_PER_JOB = 100;
    /** 执行记录清理单批行数 */
    private static final int RUN_PURGE_BATCH = 2000;
    /** 健康度/最近一次状态一次拉取的上限（个人资产默认上限 20 个任务，够覆盖每任务 100 条） */
    private static final int RUN_SCAN_LIMIT = 2000;
    /** 失败重试的边界：次数与间隔都要有上限，否则一个坏任务能长时间占住线程 */
    private static final int MAX_RETRIES_CAP = 5;
    private static final int MIN_RETRY_INTERVAL_SEC = 10;
    private static final int MAX_RETRY_INTERVAL_SEC = 3600;
    /** 单任务超时边界 */
    private static final int MIN_TIMEOUT_SEC = 30;
    private static final int MAX_TIMEOUT_SEC = 86_400;
    private static final int PREVIEW_MAX_COUNT = 10;
    /** 通知偏好 */
    private static final String NOTIFY_ALL = "all";
    private static final String NOTIFY_FAILURE = "failure";
    private static final String NOTIFY_NONE = "none";
    /**
     * Spring 的 {@link CronExpression} **只接受 6 段**（含秒），而用户与平台版口径都是标准 5 段
     * （分 时 日 月 周）⇒ 解析前补一个秒位。直接喂 5 段会抛
     * "Cron expression must consist of 6 fields"。
     */
    private static final String SPRING_SECONDS_PREFIX = "0 ";

    private final ScheduledJobMapper jobMapper;
    private final ScheduledRunMapper runMapper;
    private final ConfigService configService;
    private final ChatService chatService;
    private final SessionService sessionService;
    private final AgentMapper agentMapper;
    /** 平台共享单行（网页操作助手）跨租户解析：本租户的查询扫不到它 */
    private final PlatformAgentLookup platformAgentLookup;
    /** 工作区：任务挂到工作区上时，结果会话要落进该工作区（校验归属也在这里） */
    private final ProjectService projectService;
    private final SessionMapper sessionMapper;
    /** 站内通知：定时任务终态（完成/失败）通知归属人。旁路语义，create 内部已全捕获 */
    private final NotificationService notificationService;
    /** 正在执行的任务 id（防同一任务上轮未跑完又被触发；单实例内有效） */
    private final Set<String> runningJobs = ConcurrentHashMap.newKeySet();
    /** 失败重试的延迟队列：重试期间任务仍占着 runningJobs，避免被下一拍或手动触发插队 */
    private final ScheduledExecutorService retryScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "scheduled-job-retry");
        t.setDaemon(true);
        return t;
    });

    @PreDestroy
    public void shutdownRetries() {
        retryScheduler.shutdownNow();
    }

    public ScheduledJobService(ScheduledJobMapper jobMapper, ScheduledRunMapper runMapper,
                               ConfigService configService, ChatService chatService,
                               SessionService sessionService, AgentMapper agentMapper,
                               NotificationService notificationService,
                               ProjectService projectService,
                               com.wenqu.ai.mapper.SessionMapper sessionMapper,
                               PlatformAgentLookup platformAgentLookup) {
        this.jobMapper = jobMapper;
        this.runMapper = runMapper;
        this.configService = configService;
        this.chatService = chatService;
        this.sessionService = sessionService;
        this.agentMapper = agentMapper;
        this.platformAgentLookup = platformAgentLookup;
        this.notificationService = notificationService;
        this.projectService = projectService;
        this.sessionMapper = sessionMapper;
    }

    // ==================== CRUD ====================

    /** 我的任务列表（时间倒序），附最近一次执行状态、健康度与运行中标记 */
    public List<ScheduledJobVo> list(String uid) {
        return list(uid, null);
    }

    /** 按工作区过滤（projectId 为空 = 全部）；工作区页据此显示「这个工作区会自己跑的任务」 */
    public List<ScheduledJobVo> list(String uid, String projectId) {
        LambdaQueryWrapper<ScheduledJob> q = new LambdaQueryWrapper<ScheduledJob>()
                .eq(ScheduledJob::getUid, uid)
                .eq(ScheduledJob::getDeleted, 0)
                .orderByDesc(ScheduledJob::getCreateTime);
        if (projectId != null && !projectId.isBlank()) {
            q.eq(ScheduledJob::getProjectId, projectId);
        }
        List<ScheduledJob> jobs = jobMapper.selectList(q);
        Map<String, List<ScheduledRun>> runsByJob = recentRuns(uid, jobs);
        Map<String, String> projectNames = projectNames(jobs);
        List<ScheduledJobVo> out = new ArrayList<>(jobs.size());
        for (ScheduledJob job : jobs) {
            List<ScheduledRun> runs = runsByJob.getOrDefault(job.getId(), List.of());
            out.add(toVo(job, projectNames, runs));
        }
        return out;
    }

    public ScheduledJobVo detail(String uid, String id) {
        ScheduledJob job = mustOwn(uid, id);
        return toVo(job, projectNames(List.of(job)),
                recentRuns(uid, List.of(job)).getOrDefault(job.getId(), List.of()));
    }

    /**
     * 页头总览：今天还要跑什么、最近稳不稳、哪几个需要处理。
     * <p>统计口径与列表卡面同源（都基于同一次执行记录扫描），避免页头说 90%、卡片点阵却是 5/7。
     */
    public ScheduledJobOverviewVo overview(String uid) {
        List<ScheduledJob> jobs = jobMapper.selectList(new LambdaQueryWrapper<ScheduledJob>()
                .eq(ScheduledJob::getUid, uid)
                .eq(ScheduledJob::getDeleted, 0));
        Map<String, List<ScheduledRun>> runsByJob = recentRuns(uid, jobs);
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime dayStart = LocalDate.now().atStartOfDay();
        LocalDateTime dayEnd = dayStart.plusDays(1);

        int enabled = 0;
        int running = 0;
        int todayRuns = 0;
        int todayDue = 0;
        int attention = 0;
        LocalDateTime next = null;
        for (ScheduledJob job : jobs) {
            if (runningJobs.contains(job.getId())){ running++; }
            if (Integer.valueOf(1).equals(job.getEnabled())) {
                enabled++;
                if (job.getNextRunAt() != null && job.getNextRunAt().isBefore(dayEnd)) {
                    todayDue++;
                }
            }
            if (job.getNextRunAt() != null && Integer.valueOf(1).equals(job.getEnabled())
                    && (next == null || job.getNextRunAt().isBefore(next))) {
                next = job.getNextRunAt();
            }
            List<ScheduledRun> runs = runsByJob.getOrDefault(job.getId(), List.of());
            boolean live = runningJobs.contains(job.getId());
            Health h = healthOf(runs, live);
            if (h.consecutiveFailures() >= 2 || (!runs.isEmpty() && "failed".equals(runs.get(0).getStatus()))) {
                attention++;
            }
            for (ScheduledRun run : runs) {
                LocalDateTime at = run.getStartedAt() == null ? run.getCreateTime() : run.getStartedAt();
                if (at != null && !at.isBefore(dayStart) && at.isBefore(dayEnd)
                        && !"running".equals(run.getStatus())) {
                    todayRuns++;
                }
            }
        }

        int runs7d = 0;
        int failed7d = 0;
        int succeeded7d = 0;
        LocalDateTime cutoff = now.minusDays(7);
        for (List<ScheduledRun> runs : runsByJob.values()) {
            for (ScheduledRun run : runs) {
                LocalDateTime at = run.getCreateTime() == null ? run.getStartedAt() : run.getCreateTime();
                if (at == null || at.isBefore(cutoff)){ continue; }
                runs7d++;
                if ("failed".equals(run.getStatus())){ failed7d++; }
                else if ("succeeded".equals(run.getStatus())){ succeeded7d++; }
            }
        }
        int rate = 0;
        int finished = succeeded7d + failed7d;
        if (finished > 0){ rate = Math.round(succeeded7d * 100f / finished); }

        return new ScheduledJobOverviewVo(jobs.size(), enabled, running, todayRuns, todayDue,
                runs7d, failed7d, finished == 0 ? null : rate, attention, ts(next));
    }

    /** 周期预览：与调度器共用同一套 cron 解析，避免「预览 09:00、实际 09:01」 */
    public List<String> preview(String cron, String timezone, int count) {
        validateCron(cron, timezone);
        int n = Math.max(1, Math.min(count <= 0 ? 3 : count, PREVIEW_MAX_COUNT));
        List<String> out = new ArrayList<>(n);
        LocalDateTime cursor = LocalDateTime.now();
        for (int i = 0; i < n; i++) {
            LocalDateTime at = nextRunAt(cron, timezone, cursor);
            if (at == null){ break; }
            out.add(at.toString());
            cursor = at;
        }
        return out;
    }

    /** 跳过下一次：以 max(now, next_run_at) 为基准推进，不会因为「正好到期」而先补跑一轮 */
    public ScheduledJobVo skipNext(String uid, String id) {
        ScheduledJob job = mustOwn(uid, id);
        if (!Integer.valueOf(1).equals(job.getEnabled())) {
            throw new BizException("任务已停用，没有下一次可跳过");
        }
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime base = job.getNextRunAt() != null && job.getNextRunAt().isAfter(now)
                ? job.getNextRunAt() : now;
        LocalDateTime next = nextRunAt(job.getCron(), job.getTimezone(), base);
        if (next == null) {
            throw new BizException("当前规则不会产生下一次执行，请先修改周期");
        }
        job.setNextRunAt(next);
        jobMapper.update(null, new LambdaUpdateWrapper<ScheduledJob>()
                .eq(ScheduledJob::getId, id)
                .set(ScheduledJob::getNextRunAt, next));
        log.info("[SCHEDULED] uid={} 跳过下一次：{}（下次 {}）", uid, job.getName(), next);
        return toVo(job, projectNames(List.of(job)),
                recentRuns(uid, List.of(job)).getOrDefault(job.getId(), List.of()));
    }

    /** 撤销删除：恢复为停用态，由用户决定要不要重新启用（避免误删后又自动开跑） */
    public boolean restore(String uid, String id) {
        int n = jobMapper.restoreDeleted(id, uid);
        if (n == 0) {
            throw new BizException("任务不存在或已经恢复");
        }
        log.info("[SCHEDULED] uid={} 撤销删除定时任务 {}", uid, id);
        return true;
    }

    /**
     * 执行记录保留清理：超过保留期 + 每任务只留最近 100 条。
     * <p>结果会话不受影响——执行记录只是索引，正文仍在会话里。
     */
    public int purgeRuns() {
        int days = configService.getInt("scheduled.runRetentionDays",
                com.wenqu.ai.config.ConfigDefaults.SCHEDULED_RUN_RETENTION_DAYS);
        if (days <= 0){ return 0; }
        LocalDateTime cutoff = LocalDateTime.now().minusDays(days);
        int total = 0;
        while (true) {
            int n = runMapper.purgeExpired(cutoff, RUN_KEEP_PER_JOB, RUN_PURGE_BATCH);
            total += n;
            if (n < RUN_PURGE_BATCH){ break; }
            if (total > 1_000_000){ break; }
        }
        if (total > 0) {
            log.info("[SCHEDULED] 执行记录清理：删除 {} 条（早于 {} 或超出每任务最近 {} 条）",
                    total, cutoff, RUN_KEEP_PER_JOB);
        }
        return total;
    }

    public ScheduledJobBriefVo create(String uid, Map<String, Object> body) {
        int max = configService.getInt("scheduled.maxPerUser", 0);
        long mine = jobMapper.selectCount(new LambdaQueryWrapper<ScheduledJob>()
                .eq(ScheduledJob::getUid, uid).eq(ScheduledJob::getDeleted, 0));
        if (max > 0 && mine >= max) {
            throw new BizException("定时任务数量已达上限（" + max + " 个），请先删除不用的任务");
        }
        ScheduledJob job = new ScheduledJob();
        job.setUid(uid);
        job.setDeleted(0);
        applyBody(job, body, true);
        job.setNextRunAt(Integer.valueOf(1).equals(job.getEnabled())
                ? nextRunAt(job.getCron(), job.getTimezone(), LocalDateTime.now()) : null);
        jobMapper.insert(job);
        log.info("[SCHEDULED] uid={} 新建定时任务 {}（{}，下次 {}）", uid, job.getName(), job.getCron(), job.getNextRunAt());
        return toVo(job, projectNames(List.of(job)), List.of()).brief();
    }

    public ScheduledJobBriefVo update(String uid, String id, Map<String, Object> body) {
        ScheduledJob job = mustOwn(uid, id);
        applyBody(job, body, false);
        // 改了 cron/时区/启停都要重算下次执行时刻（否则会按旧节奏跑，用户改完看不到变化）
        job.setNextRunAt(Integer.valueOf(1).equals(job.getEnabled())
                ? nextRunAt(job.getCron(), job.getTimezone(), LocalDateTime.now()) : null);
        // next_run_at 必须走 wrapper 显式 set：updateById 的默认 NOT_NULL 策略会把 null 字段整列跳过，
        // 停用任务时「置空下次执行时刻」写不进去，刷新后仍显示旧的执行时间。
        jobMapper.update(job, new LambdaUpdateWrapper<ScheduledJob>()
                .eq(ScheduledJob::getId, id)
                .set(ScheduledJob::getNextRunAt, job.getNextRunAt()));
        return toVo(job, projectNames(List.of(job)), List.of()).brief();
    }

    public boolean delete(String uid, String id) {
        ScheduledJob job = mustOwn(uid, id);
        // 必须用 LambdaUpdateWrapper 显式 set：deleted 是全局 logic-delete-field，
        // updateById 的 SET 子句会剔除该列（逻辑删除静默失效 ⇒ 删了还在列表里）；
        // 而 next_run_at=null 在 updateById 的 NOT_NULL 策略下同样会被跳过。
        jobMapper.update(null, new LambdaUpdateWrapper<ScheduledJob>()
                .eq(ScheduledJob::getId, id)
                .set(ScheduledJob::getDeleted, 1)
                .set(ScheduledJob::getEnabled, 0)
                .set(ScheduledJob::getNextRunAt, null));
        log.info("[SCHEDULED] uid={} 删除定时任务 {}", uid, job.getName());
        return true;
    }

    /** 启停：启用时重算下次执行时刻（从"现在"往后找，不会因为停机期间错过而立刻补跑） */
    public ScheduledJobBriefVo toggle(String uid, String id, boolean enabled) {
        ScheduledJob job = mustOwn(uid, id);
        if (enabled) {
            // 归档区里不让启用：否则「归档=收工」又被戳个洞
            assertProjectActive(job.getUid(), job.getProjectId());
        }
        job.setEnabled(enabled ? 1 : 0);
        job.setNextRunAt(enabled ? nextRunAt(job.getCron(), job.getTimezone(), LocalDateTime.now()) : null);
        // 同 update()：停用要把 next_run_at 显式置空，updateById 会静默跳过 null 列；
        // 同时清掉归档快照标记——用户此刻的启停选择就是最终意图，恢复工作区时不再动它
        jobMapper.update(null, new LambdaUpdateWrapper<ScheduledJob>()
                .eq(ScheduledJob::getId, id)
                .set(ScheduledJob::getEnabled, job.getEnabled())
                .set(ScheduledJob::getPausedByArchive, 0)
                .set(ScheduledJob::getNextRunAt, job.getNextRunAt()));
        return toVo(job, projectNames(List.of(job)), List.of()).brief();
    }

    // ==================== 归档联动（ProjectService.setStatus 调用，勿在请求线程外改语义） ====================

    /**
     * 归档工作区时停用其下已启用的任务，并打快照标记。
     * <p>只停「归档那一刻还开着」的任务；用户自己停用的不碰——恢复时也只还原这一批，
     * 不会把用户特意停掉的任务擅自放跑。
     */
    public void pauseByArchive(String projectId) {
        if (projectId == null || projectId.isBlank()){ return; }
        List<ScheduledJob> jobs = jobMapper.selectList(new LambdaQueryWrapper<ScheduledJob>()
                .eq(ScheduledJob::getProjectId, projectId)
                .eq(ScheduledJob::getDeleted, 0)
                .eq(ScheduledJob::getEnabled, 1));
        for (ScheduledJob j : jobs) {
            // next_run_at 必须显式置空：updateById 的 NOT_NULL 策略会跳过 null 列，停用时留着旧时刻会误导
            jobMapper.update(null, new LambdaUpdateWrapper<ScheduledJob>()
                    .eq(ScheduledJob::getId, j.getId())
                    .set(ScheduledJob::getEnabled, 0)
                    .set(ScheduledJob::getPausedByArchive, 1)
                    .set(ScheduledJob::getNextRunAt, null));
        }
        if (!jobs.isEmpty()) {
            log.info("[SCHEDULED] 工作区归档，联动停用 {} 个定时任务 project={}", jobs.size(), projectId);
        }
    }

    /**
     * 恢复工作区时还原被归档停用的任务（按快照标记）。
     * <p>下次执行时刻从「现在」重算——归档期间错过的轮次不补跑（与手动启停同口径）。
     */
    public void resumeByArchive(String projectId) {
        if (projectId == null || projectId.isBlank()){ return; }
        List<ScheduledJob> jobs = jobMapper.selectList(new LambdaQueryWrapper<ScheduledJob>()
                .eq(ScheduledJob::getProjectId, projectId)
                .eq(ScheduledJob::getDeleted, 0)
                .eq(ScheduledJob::getPausedByArchive, 1));
        for (ScheduledJob j : jobs) {
            LocalDateTime next = nextRunAt(j.getCron(), j.getTimezone(), LocalDateTime.now());
            jobMapper.update(null, new LambdaUpdateWrapper<ScheduledJob>()
                    .eq(ScheduledJob::getId, j.getId())
                    .set(ScheduledJob::getEnabled, 1)
                    .set(ScheduledJob::getPausedByArchive, 0)
                    .set(ScheduledJob::getNextRunAt, next));
        }
        if (!jobs.isEmpty()) {
            log.info("[SCHEDULED] 工作区恢复，还原 {} 个被归档停用的定时任务 project={}", jobs.size(), projectId);
        }
    }

    /** 用户态校验：工作区已归档则抛可读错误（请求线程里用，身份取登录用户） */
    private void assertProjectActive(String uid, String projectId) {
        if (projectId == null || projectId.isBlank()){ return; }
        Project p = projectService.ownedOrNull(uid, projectId);
        if (p != null && Project.STATUS_ARCHIVED.equals(p.getStatus())) {
            throw new BizException("工作区已归档：恢复后才能新建/启用归属它的任务");
        }
    }

    /** 服务端态判定：调度线程里没有登录身份，按 id 直查（归档时 pauseByArchive 已停用，这里是防御网） */
    private boolean isProjectArchived(String projectId) {
        if (projectId == null || projectId.isBlank()){ return false; }
        Project p = projectService.byId(projectId);
        return p != null && Project.STATUS_ARCHIVED.equals(p.getStatus());
    }

    /** 某任务的执行历史（最近 limit 条） */
    public List<ScheduledRunVo> runs(String uid, String jobId, int limit) {
        mustOwn(uid, jobId);
        int n = Math.max(1, Math.min(limit <= 0 ? 20 : limit, 100));
        return runMapper.selectList(new LambdaQueryWrapper<ScheduledRun>()
                        .eq(ScheduledRun::getJobId, jobId)
                        .orderByDesc(ScheduledRun::getCreateTime)
                        .last("limit " + n))
                .stream().map(ScheduledJobService::runVo).toList();
    }

    // ==================== 调度与执行 ====================

    /**
     * 节拍扫描：把到期的启用任务派发给线程池执行（不阻塞调度线程）。
     *
     * @return 本轮到期处理的用户任务数（0=空跑——无到期任务，调用方据此免落执行日志）
     */
    public int tick() {
        LocalDateTime now = LocalDateTime.now();
        List<ScheduledJob> due = jobMapper.selectList(new LambdaQueryWrapper<ScheduledJob>()
                .eq(ScheduledJob::getEnabled, 1)
                .eq(ScheduledJob::getDeleted, 0)
                .isNotNull(ScheduledJob::getNextRunAt)
                .le(ScheduledJob::getNextRunAt, now)
                .orderByAsc(ScheduledJob::getNextRunAt)
                .last("limit " + SCAN_LIMIT));
        for (ScheduledJob job : due) {
            if (job.getEndAt() != null && !job.getEndAt().isAfter(now)) {
                log.info("[SCHEDULED] 任务「{}」已到期（{}），自动停用", job.getName(), job.getEndAt());
                insertRun(job, "scheduled", "skipped", "任务已到期，自动停用", null, null, 1);
                jobMapper.update(null, new LambdaUpdateWrapper<ScheduledJob>()
                        .eq(ScheduledJob::getId, job.getId())
                        .set(ScheduledJob::getEnabled, 0)
                        .set(ScheduledJob::getNextRunAt, null));
                notifyExpired(job);
                continue;
            }
            if (isProjectArchived(job.getProjectId())) {
                // 防御网：正常路径下归档时已联动停用（pauseByArchive），走不到这里；
                // 真到了说明任务在归档后被异常改回过启用——如实跳过、留一条记录，并自愈式停用
                log.warn("[SCHEDULED] 任务 {} 归属的工作区已归档，本轮跳过", job.getName());
                insertRun(job, "scheduled", "skipped", "工作区已归档，本轮跳过", null, null, 1);
                jobMapper.update(null, new LambdaUpdateWrapper<ScheduledJob>()
                        .eq(ScheduledJob::getId, job.getId())
                        .set(ScheduledJob::getEnabled, 0)
                        .set(ScheduledJob::getPausedByArchive, 1)
                        .set(ScheduledJob::getNextRunAt, null));
                continue;
            }
            // 先推进 next_run_at 再执行：即使执行很久，也不会在下一拍被重复触发。
            // 必须显式 wrapper 写列：updateById 的默认策略跳过 null 列，cron 永不再命中时 next 为 null
            // 写不进去，next_run_at 停在过去——之后每一拍都重新选中这条任务，整条问答流水线无限重跑
            LocalDateTime next = nextRunAt(job.getCron(), job.getTimezone(), now);
            if (next == null) {
                log.warn("[SCHEDULED] 任务「{}」的 cron 不再产生下一次执行，自动停用", job.getName());
                insertRun(job, "scheduled", "skipped", "规则不再产生下一次执行，已自动停用", null, null, 1);
                jobMapper.update(null, new LambdaUpdateWrapper<ScheduledJob>()
                        .eq(ScheduledJob::getId, job.getId())
                        .set(ScheduledJob::getEnabled, 0)
                        .set(ScheduledJob::getNextRunAt, null));
                continue;
            }
            job.setNextRunAt(next);
            jobMapper.update(null, new LambdaUpdateWrapper<ScheduledJob>()
                    .eq(ScheduledJob::getId, job.getId())
                    .set(ScheduledJob::getNextRunAt, next));
            dispatch(job, "scheduled");
        }
        return due.size();
    }

    /** 手动立即执行（异步：执行可能持续几十秒，接口立即返回，状态看执行历史） */
    public ScheduledJobVo runNow(String uid, String jobId) {
        ScheduledJob job = mustOwn(uid, jobId);
        assertProjectActive(job.getUid(), job.getProjectId());
        if (job.getEndAt() != null && !job.getEndAt().isAfter(LocalDateTime.now())) {
            throw new BizException("任务已到期，请先修改到期时间");
        }
        if (!dispatch(job, "manual")) {
            // dispatch 拒还有两种原因：真在执行（id 仍在集合里）vs 队列满被丢弃（id 已回滚）——文案分开说
            throw new BizException(runningJobs.contains(job.getId())
                    ? "该任务正在执行中，请稍候再试" : "线程池繁忙，本轮未派发，请稍候再试");
        }
        return toVo(job, projectNames(List.of(job)),
                recentRuns(uid, List.of(job)).getOrDefault(job.getId(), List.of()));
    }

    /** 提交执行（同一任务串行：上轮没跑完就跳过，并留一条 skipped 记录，便于解释"这轮为什么没输出"） */
    private boolean dispatch(ScheduledJob job, String trigger) {
        if (!runningJobs.add(job.getId())) {
            log.warn("[SCHEDULED] 任务 {} 上一轮仍在执行，本轮跳过", job.getName());
            if ("scheduled".equals(trigger)) {
                insertRun(job, trigger, "skipped", "上一轮仍在执行，本轮跳过", null, null, 1);
            }
            return false;
        }
        // execute=false=任务被丢弃且 lambda 永不执行：不回滚 runningJobs 的话 id 永久泄漏，
        // 该任务之后每轮都被判「上一轮仍在执行」直到重启，且丢弃不留任何执行记录
        if (!ThreadPoolManager.execute(() -> runChain(job, trigger, 1))) {
            runningJobs.remove(job.getId());
            log.error("[SCHEDULED] 任务 {} 提交线程池被拒（队列满/池已关闭），本轮未派发", job.getName());
            if ("scheduled".equals(trigger)) {
                insertRun(job, trigger, "skipped", "线程池繁忙，本轮未派发（下个周期照常触发）", null, null, 1);
            }
            return false;
        }
        return true;
    }

    /**
     * 执行链：跑第 attempt 次；失败且还有重试额度时把下一棒交给延迟队列（重试期间任务仍占 runningJobs）。
     * <p>只有最终终态才发通知——重试中途发一遍失败、重试成功再发一遍完成，会让人以为失败了两次。
     */
    private void runChain(ScheduledJob job, String trigger, int attempt) {
        boolean handedOff = false;
        try {
            ScheduledJob fresh = jobMapper.selectById(job.getId());
            if (fresh == null) {
                log.warn("[SCHEDULED] 任务 {} 已被删除，本轮不执行", job.getId());
                return;
            }
            if (attempt > 1 && "scheduled".equals(trigger)
                    && !Integer.valueOf(1).equals(fresh.getEnabled())) {
                log.info("[SCHEDULED] 任务「{}」已停用，取消本轮重试", fresh.getName());
                return;
            }
            // 到期与停用同理：第一次尝试后任务已到期，就不再按重试规则继续跑
            if (attempt > 1 && fresh.getEndAt() != null
                    && !fresh.getEndAt().isAfter(LocalDateTime.now())) {
                log.info("[SCHEDULED] 任务「{}」已到期，取消本轮重试", fresh.getName());
                return;
            }
            ScheduledRun run = executeAttempt(fresh, trigger, attempt);
            int maxRetries = fresh.getMaxRetries() == null ? 0
                    : Math.max(0, Math.min(fresh.getMaxRetries(), MAX_RETRIES_CAP));
            if ("failed".equals(run.getStatus()) && attempt <= maxRetries) {
                int configured = fresh.getRetryIntervalSec() == null ? 60 : fresh.getRetryIntervalSec();
                int delay = Math.max(MIN_RETRY_INTERVAL_SEC, Math.min(configured, MAX_RETRY_INTERVAL_SEC));
                final int nextAttempt = attempt + 1;
                final ScheduledJob target = fresh;
                try {
                    retryScheduler.schedule(() -> {
                        if (!ThreadPoolManager.execute(() -> runChain(target, trigger, nextAttempt))) {
                            runningJobs.remove(target.getId());
                            log.error("[SCHEDULED] 任务「{}」重试派发被拒（线程池满），已停止重试", target.getName());
                        }
                    }, delay, TimeUnit.SECONDS);
                    handedOff = true;
                    log.info("[SCHEDULED] 任务「{}」第 {} 次尝试失败，{} 秒后重试（最多 {} 次）",
                            fresh.getName(), attempt, delay, maxRetries);
                } catch (RejectedExecutionException e) {
                    log.warn("[SCHEDULED] 任务「{}」重试调度被拒，按最终失败收口：{}", fresh.getName(), e.getMessage());
                }
            }
            if (!handedOff){ notifyRunOutcome(fresh, run); }
        } catch (Exception e) {
            log.error("[SCHEDULED] 任务「{}」执行链异常：{}", job.getName(), e.getMessage(), e);
        } finally {
            if (!handedOff){ runningJobs.remove(job.getId()); }
        }
    }

    /**
     * 跑一轮：懒创建结果会话 → 用收集型通道调问答流水线 → 等结束 → 记录状态。
     * <p>归属身份走参数（{@code userId}）而不是 {@code RequestUser}——流水线跑在独立线程池里，
     * 那里没有请求上下文（这是既有事实，网页问答同理）。
     */
    private ScheduledRun executeAttempt(ScheduledJob job, String trigger, int attempt) {
        long t0 = System.currentTimeMillis();
        ScheduledRun run = insertRun(job, trigger, "running", null, null, null, attempt);
        try {
            // 一个任务一个会话：首轮创建并按任务名命名，之后每轮追加（历史执行连起来看）
            String sessionId = job.getSessionId();
            if (sessionId == null || sessionId.isBlank()) {
                sessionId = sessionService.createSession(job.getUid());
                sessionService.renameSession(job.getUid(), sessionId, "定时任务 · " + job.getName());
                job.setSessionId(sessionId);
                // 只写 session_id：执行期间用户可能改了周期/通知等配置，updateById 会把手里的旧值盖回去
                jobMapper.update(null, new LambdaUpdateWrapper<ScheduledJob>()
                        .eq(ScheduledJob::getId, job.getId())
                        .set(ScheduledJob::getSessionId, sessionId));
            } else {
                sessionService.ensureSession(sessionId, job.getUid());
            }
            // 任务挂工作区：把结果会话的归属对齐到工作区（改绑也生效），产物与沙盒工作目录随之前进
            if (job.getProjectId() != null && !job.getProjectId().isBlank()) {
                sessionMapper.update(null,
                        new LambdaUpdateWrapper<com.wenqu.ai.model.Session>()
                                .eq(com.wenqu.ai.model.Session::getId, sessionId)
                                .set(com.wenqu.ai.model.Session::getProjectId, job.getProjectId()));
            }
            run.setSessionId(sessionId);
            runMapper.updateById(run);

            int timeoutMs = job.getTimeoutSec() != null && job.getTimeoutSec() > 0
                    ? Math.max(MIN_TIMEOUT_SEC, Math.min(job.getTimeoutSec(), MAX_TIMEOUT_SEC)) * 1000
                    : Math.max(30_000, configService.getInt("scheduled.timeoutMs", 3_600_000));
            CollectingSseEmitter sink = new CollectingSseEmitter();
            try {
                chatService.chat(ChatCommand.builder()
                        .sessionId(sessionId).question(job.getPrompt()).userId(job.getUid())
                        .deepThink(Integer.valueOf(1).equals(job.getDeepThink()))
                        .agentId(job.getAgentId()).modelOverride(job.getModelRef())
                        // 发起方身份：通知与账本按「定时任务『名』」区分这一轮
                        .source(TurnSource.SCHEDULED).sourceName(job.getName())
                        .build(), sink);
                if (!sink.awaitDone(timeoutMs)) {
                    throw new IllegalStateException("执行超时（" + timeoutMs + " ms 内未收到完成事件）");
                }
                if (sink.lastError() != null && !sink.lastError().isBlank()) {
                    throw new IllegalStateException(sink.lastError());
                }
                run.setStatus("succeeded");
                run.setAnswer(trimTo(sink.answer(), ANSWER_PREVIEW));
            } finally {
                // 收集型通道不触发 onCompletion，必须主动清登记，否则 ChatRunRuntime 的 ACTIVE_SSE 残留
                ChatRunRuntime.forgetSseChannel(sink);
            }
        } catch (Exception e) {
            run.setStatus("failed");
            run.setError(trimTo(String.valueOf(e.getMessage()), 500));
            log.warn("[FAIL-LOUD] 定时任务执行失败 job={} name={} attempt={}: {}",
                    job.getId(), job.getName(), attempt, e.getMessage());
        } finally {
            LocalDateTime finished = LocalDateTime.now();
            run.setFinishedAt(finished);
            if (run.getStartedAt() != null) {
                run.setDurationMs((int) Math.min(Integer.MAX_VALUE,
                        Duration.between(run.getStartedAt(), finished).toMillis()));
            }
            runMapper.updateById(run);
            // 同样只写 last_run_at，避免把执行期间的用户修改覆盖回旧值
            jobMapper.update(null, new LambdaUpdateWrapper<ScheduledJob>()
                    .eq(ScheduledJob::getId, job.getId())
                    .set(ScheduledJob::getLastRunAt, run.getStartedAt()));
            log.info("[SCHEDULED] 任务「{}」第 {} 次执行结束：status={} 用时={}ms session={}",
                    job.getName(), attempt, run.getStatus(), System.currentTimeMillis() - t0, run.getSessionId());
        }
        return run;
    }

    /**
     * 终态站内通知（对齐 notifyRunOutcome 模式；create 旁路语义，失败不影响收口）：
     * 执行全程在后台线程，归属人不在现场——成功告知「结果已就绪」（答案在结果会话里），
     * 失败告知原因。skipped 是「上轮还在跑」的过程说明，落了执行记录即可，不发通知。
     * <p>按任务的通知偏好过滤：all=完成和失败，failure=仅失败，none=不通知。
     */
    private void notifyRunOutcome(ScheduledJob job, ScheduledRun run) {
        String pref = job.getNotifyOn() == null ? NOTIFY_ALL : job.getNotifyOn();
        if (NOTIFY_NONE.equals(pref)){ return; }
        String status = run.getStatus();
        String sid = run.getSessionId();
        int attempt = run.getAttempt() == null ? 1 : run.getAttempt();
        if ("succeeded".equals(status)) {
            if (NOTIFY_FAILURE.equals(pref)){ return; }
            String title = attempt > 1
                    ? "定时任务「" + job.getName() + "」重试后完成"
                    : "定时任务「" + job.getName() + "」执行完成";
            String body = attempt > 1
                    ? "第 " + attempt + " 次尝试成功，本轮结果已写入结果会话，点击查看。"
                    : "本轮结果已写入结果会话，点击查看。";
            notificationService.create(job.getUid(), Notification.TYPE_SCHEDULE_DONE,
                    title, body, sid == null ? null : "session", sid);
        } else if ("failed".equals(status)) {
            String reason = run.getError() == null ? "执行异常，详情见执行历史。" : run.getError();
            if (attempt > 1){ reason = reason + "（已尝试 " + attempt + " 次）"; }
            notificationService.create(job.getUid(), Notification.TYPE_SCHEDULE_FAILED,
                    "定时任务「" + job.getName() + "」执行失败",
                    reason,
                    sid == null ? null : "session", sid, "job:" + job.getId(), null);
        }
    }

    /** 任务到期停用通知：只在不是「不通知」时发；到期是生命周期事件，不是失败 */
    private void notifyExpired(ScheduledJob job) {
        String pref = job.getNotifyOn() == null ? NOTIFY_ALL : job.getNotifyOn();
        if (NOTIFY_NONE.equals(pref)){ return; }
        notificationService.create(job.getUid(), Notification.TYPE_SCHEDULE_EXPIRED,
                "定时任务「" + job.getName() + "」已到期停用",
                "已到达设定的到期时间，任务自动停用；需要继续运行请修改到期时间并重新启用。",
                job.getSessionId() == null ? null : "session", job.getSessionId(),
                // 与失败通知分开去重：同一任务「失败过」和「到期停用」是两件事，合并会只剩一条错类型
                "job-expired:" + job.getId(), null);
    }

    // ==================== cron ====================

    /** 校验 cron 与 timezone：**必须 5 段**（分 时 日 月 周）——与平台版口径一致（不接受含秒写法） */
    public static void validateCron(String cron, String timezone) {
        String c = normalizeCron(cron);
        if (c.isEmpty()){ throw new BizException("定时规则不能为空"); }
        if (c.split(" ").length != 5) {
            throw new BizException("定时规则需为 5 段（分 时 日 月 周），如 0 9 * * 1-5 表示工作日 9 点");
        }
        try {
            CronExpression.parse(SPRING_SECONDS_PREFIX + c);
        } catch (IllegalArgumentException e) {
            // 不把 Spring 的内部报错（含补位后的 6 段写法）透给用户，避免"我写的是 5 段它却说 6 段"
            throw new BizException("定时规则不合法（写法：分 时 日 月 周），如 0 9 * * 1-5 表示工作日 9 点");
        }
        zoneOf(timezone);
    }

    /**
     * 下一次执行时刻：cron 按 timezone 解释，得到**绝对时刻**后转成系统默认时区表示
     * （库里的 DATETIME 与 {@code LocalDateTime.now()} 比较，必须同一时区口径）。
     */
    public static LocalDateTime nextRunAt(String cron, String timezone, LocalDateTime after) {
        CronExpression expr = CronExpression.parse(SPRING_SECONDS_PREFIX + normalizeCron(cron));
        ZonedDateTime next = expr.next(after.atZone(zoneOf(timezone)));
        return next == null ? null : next.withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
    }

    private static String normalizeCron(String cron) {
        return cron == null ? "" : cron.trim().replaceAll("\\s+", " ");
    }

    private static ZoneId zoneOf(String timezone) {
        String tz = (timezone == null || timezone.isBlank()) ? DEFAULT_ZONE : timezone.trim();
        try {
            return ZoneId.of(tz);
        } catch (Exception e) {
            throw new BizException("时区不合法：" + tz + "（如 Asia/Shanghai）");
        }
    }

    // ==================== 内部工具 ====================

    private ScheduledJob mustOwn(String uid, String id) {
        ScheduledJob job = id == null ? null : jobMapper.selectById(id);
        if (job == null || Integer.valueOf(1).equals(job.getDeleted())){ throw new BizException("定时任务不存在"); }
        if (!job.getUid().equals(uid)){ throw new BizException("无权操作他人的定时任务"); }
        return job;
    }

    private void applyBody(ScheduledJob job, Map<String, Object> body, boolean creating) {
        if (body == null){ body = Map.of(); }
        Object name = body.get("name");
        if (creating || name != null) {
            String n = str(name);
            if (n.isEmpty()){ throw new BizException("请填写任务名称"); }
            job.setName(trimTo(n, MAX_NAME));
        }
        Object prompt = body.get("prompt");
        if (creating || prompt != null) {
            String p = str(prompt);
            if (p.isEmpty()){ throw new BizException("请填写每轮发送给智能体的指令"); }
            job.setPrompt(trimTo(p, MAX_PROMPT));
        }
        Object projectId = body.get("projectId");
        if (creating || projectId != null) {
            String pid = str(projectId).trim();
            if (pid.isEmpty()) {
                job.setProjectId(null);
            } else {
                // fail-loud：绑一个不属于自己的工作区，等于让任务往别人的目录里写东西
                if (projectService.ownedOrNull(job.getUid(), pid) == null) {
                    throw new BizException("工作区不存在或不属于你：" + pid);
                }
                // 归档=收工：不给已归档的工作区塞新任务（恢复后再绑）
                assertProjectActive(job.getUid(), pid);
                job.setProjectId(pid);
            }
        }
        Object cron = body.get("cron");
        if (creating || cron != null) {
            String c = normalizeCron(str(cron));
            String tz = body.get("timezone") != null ? str(body.get("timezone"))
                    : (job.getTimezone() == null ? DEFAULT_ZONE : job.getTimezone());
            validateCron(c, tz);
            job.setCron(c);
            job.setTimezone(tz);
        }
        if (body.containsKey("agentId")) {
            String agentId = str(body.get("agentId"));
            if (!agentId.isEmpty() && resolveAgent(agentId) == null) {
                throw new BizException("指定的智能体不存在");
            }
            job.setAgentId(agentId.isEmpty() ? null : agentId);
        }
        if (body.containsKey("modelRef")) {
            String ref = str(body.get("modelRef"));
            job.setModelRef(ref.isEmpty() ? null : ref);
        }
        // ---- 任务级运行配置 ----
        Object notifyOn = body.get("notifyOn");
        if (creating || notifyOn != null) {
            String n = str(notifyOn).toLowerCase();
            if (n.isEmpty()){ n = NOTIFY_ALL; }
            if (!Set.of(NOTIFY_ALL, NOTIFY_FAILURE, NOTIFY_NONE).contains(n)) {
                throw new BizException("通知偏好只能是 all / failure / none");
            }
            job.setNotifyOn(n);
        }
        Object maxRetries = body.get("maxRetries");
        if (creating || maxRetries != null) {
            int v = intOr(maxRetries, 0);
            if (v < 0 || v > MAX_RETRIES_CAP) {
                throw new BizException("失败重试次数需在 0~" + MAX_RETRIES_CAP + " 之间");
            }
            job.setMaxRetries(v);
        }
        Object retryInterval = body.get("retryIntervalSec");
        if (creating || retryInterval != null) {
            int v = intOr(retryInterval, 60);
            if (v < MIN_RETRY_INTERVAL_SEC || v > MAX_RETRY_INTERVAL_SEC) {
                throw new BizException("重试间隔需在 " + MIN_RETRY_INTERVAL_SEC + "~" + MAX_RETRY_INTERVAL_SEC + " 秒之间");
            }
            job.setRetryIntervalSec(v);
        }
        if (body.containsKey("timeoutSec")) {
            Integer v = nullableInt(body.get("timeoutSec"));
            if (v != null && (v < MIN_TIMEOUT_SEC || v > MAX_TIMEOUT_SEC)) {
                throw new BizException("单轮超时需在 " + MIN_TIMEOUT_SEC + "~" + MAX_TIMEOUT_SEC + " 秒之间，留空跟随全局");
            }
            job.setTimeoutSec(v);
        }
        if (body.containsKey("endAt")) {
            LocalDateTime v = parseDateTime(body.get("endAt"));
            if (v != null && !v.isAfter(LocalDateTime.now())) {
                throw new BizException("到期时间必须晚于当前时间");
            }
            job.setEndAt(v);
        }

        if (body.containsKey("deepThink")) {
            job.setDeepThink(bool(body.get("deepThink")) ? 1 : 0);
        } else if (creating) {
            job.setDeepThink(0);
        }
        if (body.containsKey("enabled")) {
            job.setEnabled(bool(body.get("enabled")) ? 1 : 0);
            // 显式改启停=用户意图，清掉归档快照标记——否则恢复工作区时会和用户的选择打架
            // （用户特意停掉的被擅自放跑，或特意开着的被再放跑一遍）
            job.setPausedByArchive(0);
        } else if (creating) {
            job.setEnabled(1);
        }
        if (creating) {
            if (job.getNotifyOn() == null){ job.setNotifyOn(NOTIFY_ALL); }
            if (job.getMaxRetries() == null){ job.setMaxRetries(0); }
            if (job.getRetryIntervalSec() == null){ job.setRetryIntervalSec(60); }
        }
    }

    /** 一次拉取本用户所有任务的最近执行记录，按任务分组；避免列表逐卡查一次（N+1） */
    private Map<String, List<ScheduledRun>> recentRuns(String uid, List<ScheduledJob> jobs) {
        if (jobs == null || jobs.isEmpty()){ return Map.of(); }
        List<String> ids = jobs.stream().map(ScheduledJob::getId).toList();
        List<ScheduledRun> runs = runMapper.selectList(new LambdaQueryWrapper<ScheduledRun>()
                .eq(ScheduledRun::getUid, uid)
                .in(ScheduledRun::getJobId, ids)
                .orderByDesc(ScheduledRun::getCreateTime)
                .last("limit " + RUN_SCAN_LIMIT));
        Map<String, List<ScheduledRun>> out = new HashMap<>();
        for (ScheduledRun run : runs) {
            out.computeIfAbsent(run.getJobId(), k -> new ArrayList<>()).add(run);
        }
        return out;
    }

    /** 任务归属的工作区名（列表展示 chip 用）；按 projectId 去重查询 */
    private Map<String, String> projectNames(List<ScheduledJob> jobs) {
        Map<String, String> out = new HashMap<>();
        for (ScheduledJob job : jobs) {
            String pid = job.getProjectId();
            if (pid == null || pid.isBlank() || out.containsKey(pid)){ continue; }
            Project p = projectService.byId(pid);
            out.put(pid, p == null ? null : p.getName());
        }
        return out;
    }

    private Health healthOf(List<ScheduledRun> runs, boolean live) {
        LocalDateTime cutoff = LocalDateTime.now().minusDays(7);
        int runs7d = 0;
        int failed7d = 0;
        int succeeded = 0;
        int failed = 0;
        int consecutive = 0;
        boolean counting = true;
        List<String> recent = new ArrayList<>(7);
        for (ScheduledRun run : runs) {
            String status = run.getStatus();
            // 没有活线程兜着的 running 视为失败：与卡片上「上次失败」的口径一致
            if (!live && "running".equals(status)){ status = "failed"; }
            if (recent.size() < 7){ recent.add(status); }
            LocalDateTime at = run.getCreateTime() == null ? run.getStartedAt() : run.getCreateTime();
            if (at != null && !at.isBefore(cutoff)) {
                runs7d++;
                if ("failed".equals(status)){ failed7d++; }
            }
            if ("succeeded".equals(status)){ succeeded++; }
            else if ("failed".equals(status)){ failed++; }
            if (counting && !"running".equals(status)) {
                if ("failed".equals(status)){ consecutive++; }
                else { counting = false; }
            }
        }
        int finished = succeeded + failed;
        Integer rate = finished == 0 ? null : Math.round(succeeded * 100f / finished);
        return new Health(runs7d, failed7d, rate, consecutive, recent);
    }

    private Map<String, Object> healthDto(Health h) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("runs7d", h.runs7d());
        m.put("failed7d", h.failed7d());
        m.put("successRate7d", h.successRate7d());
        m.put("consecutiveFailures", h.consecutiveFailures());
        m.put("recentRuns", h.recentRuns());
        return m;
    }

    private record Health(int runs7d, int failed7d, Integer successRate7d,
                          int consecutiveFailures, List<String> recentRuns) {}

    private ScheduledRun insertRun(ScheduledJob job, String trigger, String status,
                                   String error, String answer, String sessionId, int attempt) {
        ScheduledRun run = new ScheduledRun();
        run.setJobId(job.getId());
        run.setUid(job.getUid());
        run.setSessionId(sessionId);
        run.setTriggerType(trigger);
        run.setAttempt(Math.max(1, attempt));
        run.setStatus(status);
        run.setAnswer(answer);
        run.setError(error);
        LocalDateTime now = LocalDateTime.now();
        run.setStartedAt(now);
        run.setCreateTime(now);
        if (!"running".equals(status)) {
            run.setFinishedAt(now);
            run.setDurationMs(0);
        }
        runMapper.insert(run);
        return run;
    }

    /** 解析任务绑定的智能体：本租户优先，平台共享单行（网页操作助手）在保留租户里，单独补取 */
    private Agent resolveAgent(String agentId) {
        if (agentId == null || agentId.isBlank()){ return null; }
        Agent a = agentMapper.selectById(agentId);
        return a != null ? a : platformAgentLookup.find(agentId);
    }

    /**
     * 任务视图：实体字段 + 上次执行明细 + 近 7 天健康度。
     * <p>{@code runs == null} 表示这条路径不带执行态（新建/更新/启停的回包），此时两字段不出现。
     */
    private ScheduledJobVo toVo(ScheduledJob job, Map<String, String> projectNames, List<ScheduledRun> runs) {
        Agent agent = job.getAgentId() == null ? null : resolveAgent(job.getAgentId());
        return new ScheduledJobVo(
                job.getProjectId() == null ? "" : job.getProjectId(),
                job.getProjectId() == null ? null : projectNames.get(job.getProjectId()),
                job.getId(),
                job.getName(),
                job.getPrompt(),
                job.getAgentId(),
                agent == null ? null : agent.getName(),
                job.getCron(),
                job.getTimezone(),
                Integer.valueOf(1).equals(job.getDeepThink()),
                job.getModelRef(),
                job.getNotifyOn() == null ? NOTIFY_ALL : job.getNotifyOn(),
                job.getMaxRetries() == null ? 0 : job.getMaxRetries(),
                job.getRetryIntervalSec() == null ? 60 : job.getRetryIntervalSec(),
                job.getTimeoutSec(),
                ts(job.getEndAt()),
                Integer.valueOf(1).equals(job.getEnabled()),
                runningJobs.contains(job.getId()),
                ts(job.getNextRunAt()),
                ts(job.getLastRunAt()),
                job.getSessionId(),
                ts(job.getCreateTime()),
                lastRunVo(job, runs),
                healthVo(healthOf(runs, runningJobs.contains(job.getId()))));
    }

    /** 上次执行明细（重启残留的 running 行按失败呈现，不改库）。 */
    private ScheduledRunVo lastRunVo(ScheduledJob job, List<ScheduledRun> runs) {
        ScheduledRun last = runs.isEmpty() ? null : runs.get(0);
        if (last == null){ return null; }
        boolean live = runningJobs.contains(job.getId());
        boolean stale = !live && "running".equals(last.getStatus());
        return new ScheduledRunVo(
                last.getId(), last.getJobId(), last.getSessionId(), last.getTriggerType(),
                last.getAttempt() == null ? 1 : last.getAttempt(),
                // 重启残留的 running 行只影响展示、不改库：否则页面永远转圈，用户以为还在跑
                stale ? "failed" : last.getStatus(),
                last.getAnswer(),
                stale ? "执行中断或应用重启，本轮未收口" : last.getError(),
                ts(last.getStartedAt()), ts(last.getFinishedAt()),
                last.getDurationMs() == null ? null : last.getDurationMs().longValue());
    }

    /** 执行记录实体 → 视图（列表接口用）。 */
    private static ScheduledRunVo runVo(ScheduledRun run) {
        return new ScheduledRunVo(
                run.getId(), run.getJobId(), run.getSessionId(), run.getTriggerType(),
                run.getAttempt() == null ? 1 : run.getAttempt(), run.getStatus(),
                run.getAnswer(), run.getError(), ts(run.getStartedAt()), ts(run.getFinishedAt()),
                run.getDurationMs() == null ? null : run.getDurationMs().longValue());
    }

    private static ScheduledJobHealthVo healthVo(Health h) {
        return new ScheduledJobHealthVo(h.runs7d(), h.failed7d(), h.successRate7d(),
                h.consecutiveFailures(), h.recentRuns());
    }

    private static int intOr(Object o, int def) {
        if (o == null){ return def; }
        try {
            return Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception e) {
            throw new BizException("需要填写数字：" + o);
        }
    }

    private static Integer nullableInt(Object o) {
        String s = str(o);
        if (s.isEmpty()){ return null; }
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            throw new BizException("需要填写数字：" + o);
        }
    }

    private static LocalDateTime parseDateTime(Object o) {
        String s = str(o);
        if (s.isEmpty()){ return null; }
        try {
            return LocalDateTime.parse(s.replace(' ', 'T'));
        } catch (Exception e) {
            throw new BizException("时间格式不正确：" + s + "（示例 2026-12-31 18:00:00）");
        }
    }

    private static String ts(LocalDateTime t) {
        return t == null ? null : t.toString();
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static boolean bool(Object o) {
        if (o == null){ return false; }
        if (o instanceof Boolean b){ return b; }
        return "true".equalsIgnoreCase(String.valueOf(o)) || "1".equals(String.valueOf(o));
    }

    private static String trimTo(String s, int max) {
        if (s == null){ return null; }
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max);
    }
}
