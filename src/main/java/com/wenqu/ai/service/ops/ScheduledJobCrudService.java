package com.wenqu.ai.service.ops;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.ScheduledJobMapper;
import com.wenqu.ai.mapper.ScheduledRunMapper;
import com.wenqu.ai.model.Workspace;
import com.wenqu.ai.model.ScheduledJob;
import com.wenqu.ai.model.ScheduledRun;
import com.wenqu.ai.vo.schedule.ScheduledJobBriefVo;
import com.wenqu.ai.vo.schedule.ScheduledJobVo;
import com.wenqu.ai.vo.schedule.ScheduledRunVo;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.workspace.WorkspaceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 定时任务 CRUD、归档联动与执行记录查询。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class ScheduledJobCrudService {

    /** 单任务保留的执行记录条数（与保留天数共同生效） */
    private static final int RUN_KEEP_PER_JOB = 100;
    /** 执行记录清理单批行数 */
    private static final int RUN_PURGE_BATCH = 2000;

    private final ScheduledJobMapper jobMapper;
    private final ScheduledRunMapper runMapper;
    private final ConfigService configService;
    private final WorkspaceService projectService;
    private final ScheduledJobBodyApplier bodyApplier;
    private final ScheduledJobViewAssembler viewAssembler;
    private final ScheduledJobRuntimeState runtimeState;

    /** 我的任务列表（时间倒序），附最近一次执行状态、健康度与运行中标记 */
    List<ScheduledJobVo> list(String uid) {
        return list(uid, null);
    }

    /** 按工作区过滤（workspaceId 为空 = 全部）；工作区页据此显示「这个工作区会自己跑的任务」 */
    List<ScheduledJobVo> list(String uid, String workspaceId) {
        LambdaQueryWrapper<ScheduledJob> q = new LambdaQueryWrapper<ScheduledJob>()
                .eq(ScheduledJob::getUid, uid)
                .eq(ScheduledJob::getDeleted, 0)
                .orderByDesc(ScheduledJob::getCreateTime);
        if (workspaceId != null && !workspaceId.isBlank()) {
            q.eq(ScheduledJob::getWorkspaceId, workspaceId);
        }
        List<ScheduledJob> jobs = jobMapper.selectList(q);
        Map<String, List<ScheduledRun>> runsByJob = viewAssembler.recentRuns(uid, jobs);
        Map<String, String> workspaceNames = viewAssembler.workspaceNames(jobs);
        List<ScheduledJobVo> out = new ArrayList<>(jobs.size());
        for (ScheduledJob job : jobs) {
            List<ScheduledRun> runs = runsByJob.getOrDefault(job.getId(), List.of());
            out.add(viewAssembler.toVo(job, workspaceNames, runs, runtimeState.runningJobs()));
        }
        return out;
    }

    ScheduledJobVo detail(String uid, String id) {
        ScheduledJob job = mustOwn(uid, id);
        return voOf(uid, job);
    }

    /** 跳过下一次：以 max(now, next_run_at) 为基准推进，不会因为「正好到期」而先补跑一轮 */
    ScheduledJobVo skipNext(String uid, String id) {
        ScheduledJob job = mustOwn(uid, id);
        if (!Integer.valueOf(1).equals(job.getEnabled())) {
            throw new BizException("任务已停用，没有下一次可跳过");
        }
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime base = job.getNextRunAt() != null && job.getNextRunAt().isAfter(now)
                ? job.getNextRunAt() : now;
        LocalDateTime next = ScheduledJobCron.nextRunAt(job.getCron(), job.getTimezone(), base);
        if (next == null) {
            throw new BizException("当前规则不会产生下一次执行，请先修改周期");
        }
        job.setNextRunAt(next);
        jobMapper.update(null, new LambdaUpdateWrapper<ScheduledJob>()
                .eq(ScheduledJob::getId, id)
                .set(ScheduledJob::getNextRunAt, next));
        log.info("[SCHEDULED] uid={} 跳过下一次：{}（下次 {}）", uid, job.getName(), next);
        return voOf(uid, job);
    }

    /** 撤销删除：恢复为停用态，由用户决定要不要重新启用（避免误删后又自动开跑） */
    boolean restore(String uid, String id) {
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
    int purgeRuns() {
        int days = configService.getInt("scheduled.runRetentionDays",
                com.wenqu.ai.config.ConfigDefaults.SCHEDULED_RUN_RETENTION_DAYS);
        if (days <= 0) {
            return 0;
        }
        LocalDateTime cutoff = LocalDateTime.now().minusDays(days);
        int total = 0;
        while (true) {
            int n = runMapper.purgeExpired(cutoff, RUN_KEEP_PER_JOB, RUN_PURGE_BATCH);
            total += n;
            if (n < RUN_PURGE_BATCH) {
                break;
            }
            if (total > 1_000_000) {
                break;
            }
        }
        if (total > 0) {
            log.info("[SCHEDULED] 执行记录清理：删除 {} 条（早于 {} 或超出每任务最近 {} 条）",
                    total, cutoff, RUN_KEEP_PER_JOB);
        }
        return total;
    }

    ScheduledJobBriefVo create(String uid, Map<String, Object> body) {
        int max = configService.getInt("scheduled.maxPerUser", 0);
        long mine = jobMapper.selectCount(new LambdaQueryWrapper<ScheduledJob>()
                .eq(ScheduledJob::getUid, uid).eq(ScheduledJob::getDeleted, 0));
        if (max > 0 && mine >= max) {
            throw new BizException("定时任务数量已达上限（" + max + " 个），请先删除不用的任务");
        }
        ScheduledJob job = new ScheduledJob();
        job.setUid(uid);
        job.setDeleted(0);
        bodyApplier.applyBody(job, body, true);
        job.setNextRunAt(Integer.valueOf(1).equals(job.getEnabled())
                ? ScheduledJobCron.nextRunAt(job.getCron(), job.getTimezone(), LocalDateTime.now()) : null);
        jobMapper.insert(job);
        log.info("[SCHEDULED] uid={} 新建定时任务 {}（{}，下次 {}）",
                uid, job.getName(), job.getCron(), job.getNextRunAt());
        return briefVo(job);
    }

    ScheduledJobBriefVo update(String uid, String id, Map<String, Object> body) {
        ScheduledJob job = mustOwn(uid, id);
        bodyApplier.applyBody(job, body, false);
        // 改了 cron/时区/启停都要重算下次执行时刻（否则会按旧节奏跑，用户改完看不到变化）
        job.setNextRunAt(Integer.valueOf(1).equals(job.getEnabled())
                ? ScheduledJobCron.nextRunAt(job.getCron(), job.getTimezone(), LocalDateTime.now()) : null);
        // next_run_at 必须走 wrapper 显式 set：updateById 的默认 NOT_NULL 策略会把 null 字段整列跳过，
        // 停用任务时「置空下次执行时刻」写不进去，刷新后仍显示旧的执行时间。
        jobMapper.update(job, new LambdaUpdateWrapper<ScheduledJob>()
                .eq(ScheduledJob::getId, id)
                .set(ScheduledJob::getNextRunAt, job.getNextRunAt()));
        return briefVo(job);
    }

    boolean delete(String uid, String id) {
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
    ScheduledJobBriefVo toggle(String uid, String id, boolean enabled) {
        ScheduledJob job = mustOwn(uid, id);
        if (enabled) {
            // 归档区里不让启用：否则「归档=收工」又被戳个洞
            assertWorkspaceActive(job.getUid(), job.getWorkspaceId());
        }
        job.setEnabled(enabled ? 1 : 0);
        job.setNextRunAt(enabled
                ? ScheduledJobCron.nextRunAt(job.getCron(), job.getTimezone(), LocalDateTime.now()) : null);
        // 同 update()：停用要把 next_run_at 显式置空，updateById 会静默跳过 null 列；
        // 同时清掉归档快照标记——用户此刻的启停选择就是最终意图，恢复工作区时不再动它
        jobMapper.update(null, new LambdaUpdateWrapper<ScheduledJob>()
                .eq(ScheduledJob::getId, id)
                .set(ScheduledJob::getEnabled, job.getEnabled())
                .set(ScheduledJob::getPausedByArchive, 0)
                .set(ScheduledJob::getNextRunAt, job.getNextRunAt()));
        return briefVo(job);
    }

    /**
     * 归档工作区时停用其下已启用的任务，并打快照标记。
     * <p>只停「归档那一刻还开着」的任务；用户自己停用的不碰——恢复时也只还原这一批，
     * 不会把用户特意停掉的任务擅自放跑。
     */
    void pauseByArchive(String workspaceId) {
        if (workspaceId == null || workspaceId.isBlank()) {
            return;
        }
        List<ScheduledJob> jobs = jobMapper.selectList(new LambdaQueryWrapper<ScheduledJob>()
                .eq(ScheduledJob::getWorkspaceId, workspaceId)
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
            log.info("[SCHEDULED] 工作区归档，联动停用 {} 个定时任务 project={}", jobs.size(), workspaceId);
        }
    }

    /**
     * 恢复工作区时还原被归档停用的任务（按快照标记）。
     * <p>下次执行时刻从「现在」重算——归档期间错过的轮次不补跑（与手动启停同口径）。
     */
    void resumeByArchive(String workspaceId) {
        if (workspaceId == null || workspaceId.isBlank()) {
            return;
        }
        List<ScheduledJob> jobs = jobMapper.selectList(new LambdaQueryWrapper<ScheduledJob>()
                .eq(ScheduledJob::getWorkspaceId, workspaceId)
                .eq(ScheduledJob::getDeleted, 0)
                .eq(ScheduledJob::getPausedByArchive, 1));
        for (ScheduledJob j : jobs) {
            LocalDateTime next = ScheduledJobCron.nextRunAt(j.getCron(), j.getTimezone(), LocalDateTime.now());
            jobMapper.update(null, new LambdaUpdateWrapper<ScheduledJob>()
                    .eq(ScheduledJob::getId, j.getId())
                    .set(ScheduledJob::getEnabled, 1)
                    .set(ScheduledJob::getPausedByArchive, 0)
                    .set(ScheduledJob::getNextRunAt, next));
        }
        if (!jobs.isEmpty()) {
            log.info("[SCHEDULED] 工作区恢复，还原 {} 个被归档停用的定时任务 project={}", jobs.size(), workspaceId);
        }
    }

    /** 用户态校验：工作区已归档则抛可读错误（请求线程里用，身份取登录用户） */
    void assertWorkspaceActive(String uid, String workspaceId) {
        if (workspaceId == null || workspaceId.isBlank()) {
            return;
        }
        Workspace p = projectService.ownedOrNull(uid, workspaceId);
        if (p != null && Workspace.STATUS_ARCHIVED.equals(p.getStatus())) {
            throw new BizException("工作区已归档：恢复后才能新建/启用归属它的任务");
        }
    }

    /** 服务端态判定：调度线程里没有登录身份，按 id 直查（归档时 pauseByArchive 已停用，这里是防御网） */
    boolean isWorkspaceArchived(String workspaceId) {
        if (workspaceId == null || workspaceId.isBlank()) {
            return false;
        }
        Workspace p = projectService.byId(workspaceId);
        return p != null && Workspace.STATUS_ARCHIVED.equals(p.getStatus());
    }

    /** 某任务的执行历史（最近 limit 条） */
    List<ScheduledRunVo> runs(String uid, String jobId, int limit) {
        mustOwn(uid, jobId);
        int n = Math.max(1, Math.min(limit <= 0 ? 20 : limit, 100));
        return runMapper.selectList(new LambdaQueryWrapper<ScheduledRun>()
                        .eq(ScheduledRun::getJobId, jobId)
                        .orderByDesc(ScheduledRun::getCreateTime)
                        .last("limit " + n))
                .stream().map(ScheduledJobViewAssembler::runVo).toList();
    }

    ScheduledJob mustOwn(String uid, String id) {
        ScheduledJob job = id == null ? null : jobMapper.selectById(id);
        if (job == null || Integer.valueOf(1).equals(job.getDeleted())) {
            throw new BizException("定时任务不存在");
        }
        if (!job.getUid().equals(uid)) {
            throw new BizException("无权操作他人的定时任务");
        }
        return job;
    }

    /** 单任务视图（带最近执行与健康度）。 */
    ScheduledJobVo voOf(String uid, ScheduledJob job) {
        return viewAssembler.toVo(job, viewAssembler.workspaceNames(List.of(job)),
                viewAssembler.recentRuns(uid, List.of(job)).getOrDefault(job.getId(), List.of()),
                runtimeState.runningJobs());
    }

    private ScheduledJobBriefVo briefVo(ScheduledJob job) {
        ScheduledJobVo vo = viewAssembler.toVo(job, viewAssembler.workspaceNames(List.of(job)), List.of(),
                runtimeState.runningJobs());
        return vo.brief();
    }
}
