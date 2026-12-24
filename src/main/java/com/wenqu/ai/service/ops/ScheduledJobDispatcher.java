package com.wenqu.ai.service.ops;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.stereotype.Component;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.ScheduledJobMapper;
import com.wenqu.ai.model.ScheduledJob;
import com.wenqu.ai.thread.ThreadPoolManager;
import com.wenqu.ai.vo.schedule.ScheduledJobVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 定时任务调度：节拍扫描、派发与手动执行。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class ScheduledJobDispatcher {

    /** 单次扫描最多触发的任务数（防一次积压把线程池打满） */
    private static final int SCAN_LIMIT = 20;

    private final ScheduledJobMapper jobMapper;
    private final ScheduledJobCrudService crudService;
    private final ScheduledJobExecutor executor;
    private final ScheduledJobRuntimeState runtimeState;

    /**
     * 节拍扫描：把到期的启用任务派发给线程池执行（不阻塞调度线程）。
     *
     * @return 本轮到期处理的用户任务数（0=空跑——无到期任务，调用方据此免落执行日志）
     */
    int tick() {
        LocalDateTime now = LocalDateTime.now();
        List<ScheduledJob> due = jobMapper.selectList(new LambdaQueryWrapper<ScheduledJob>()
                .eq(ScheduledJob::getEnabled, 1)
                .eq(ScheduledJob::getDeleted, 0)
                .isNotNull(ScheduledJob::getNextRunAt)
                .le(ScheduledJob::getNextRunAt, now)
                .orderByAsc(ScheduledJob::getNextRunAt)
                .last("limit " + SCAN_LIMIT));
        for (ScheduledJob job : due) {
            if (handleExpired(job, now)) {
                continue;
            }
            if (crudService.isWorkspaceArchived(job.getWorkspaceId())) {
                skipArchived(job);
                continue;
            }
            if (!advanceNextRun(job, now)) {
                continue;
            }
            dispatch(job, "scheduled");
        }
        return due.size();
    }

    private boolean handleExpired(ScheduledJob job, LocalDateTime now) {
        if (job.getEndAt() == null || job.getEndAt().isAfter(now)) {
            return false;
        }
        log.info("[SCHEDULED] 任务「{}」已到期（{}），自动停用", job.getName(), job.getEndAt());
        executor.insertRun(new ScheduledJobExecutor.RunSpec(job, "scheduled", "skipped", "任务已到期，自动停用",
                null, null, 1));
        jobMapper.update(null, new LambdaUpdateWrapper<ScheduledJob>()
                .eq(ScheduledJob::getId, job.getId())
                .set(ScheduledJob::getEnabled, 0)
                .set(ScheduledJob::getNextRunAt, null));
        executor.notifyExpired(job);
        return true;
    }

    private void skipArchived(ScheduledJob job) {
        // 防御网：正常路径下归档时已联动停用（pauseByArchive），走不到这里；
        // 真到了说明任务在归档后被异常改回过启用——如实跳过、留一条记录，并自愈式停用
        log.warn("[SCHEDULED] 任务 {} 归属的工作区已归档，本轮跳过", job.getName());
        executor.insertRun(new ScheduledJobExecutor.RunSpec(job, "scheduled", "skipped", "工作区已归档，本轮跳过",
                null, null, 1));
        jobMapper.update(null, new LambdaUpdateWrapper<ScheduledJob>()
                .eq(ScheduledJob::getId, job.getId())
                .set(ScheduledJob::getEnabled, 0)
                .set(ScheduledJob::getPausedByArchive, 1)
                .set(ScheduledJob::getNextRunAt, null));
    }

    private boolean advanceNextRun(ScheduledJob job, LocalDateTime now) {
        // 先推进 next_run_at 再执行：即使执行很久，也不会在下一拍被重复触发。
        // 必须显式 wrapper 写列：updateById 的默认策略跳过 null 列，cron 永不再命中时 next 为 null
        // 写不进去，next_run_at 停在过去——之后每一拍都重新选中这条任务，整条问答流水线无限重跑
        LocalDateTime next = ScheduledJobCron.nextRunAt(job.getCron(), job.getTimezone(), now);
        if (next == null) {
            log.warn("[SCHEDULED] 任务「{}」的 cron 不再产生下一次执行，自动停用", job.getName());
            executor.insertRun(new ScheduledJobExecutor.RunSpec(job, "scheduled", "skipped",
                    "规则不再产生下一次执行，已自动停用", null, null, 1));
            jobMapper.update(null, new LambdaUpdateWrapper<ScheduledJob>()
                    .eq(ScheduledJob::getId, job.getId())
                    .set(ScheduledJob::getEnabled, 0)
                    .set(ScheduledJob::getNextRunAt, null));
            return false;
        }
        job.setNextRunAt(next);
        jobMapper.update(null, new LambdaUpdateWrapper<ScheduledJob>()
                .eq(ScheduledJob::getId, job.getId())
                .set(ScheduledJob::getNextRunAt, next));
        return true;
    }

    /** 手动立即执行（异步：执行可能持续几十秒，接口立即返回，状态看执行历史） */
    ScheduledJobVo runNow(String uid, String jobId) {
        ScheduledJob job = crudService.mustOwn(uid, jobId);
        crudService.assertWorkspaceActive(job.getUid(), job.getWorkspaceId());
        if (job.getEndAt() != null && !job.getEndAt().isAfter(LocalDateTime.now())) {
            throw new BizException("任务已到期，请先修改到期时间");
        }
        if (!dispatch(job, "manual")) {
            // dispatch 拒还有两种原因：真在执行（id 仍在集合里）vs 队列满被丢弃（id 已回滚）——文案分开说
            throw new BizException(runtimeState.runningJobs().contains(job.getId())
                    ? "该任务正在执行中，请稍候再试" : "线程池繁忙，本轮未派发，请稍候再试");
        }
        return crudService.voOf(uid, job);
    }

    /** 提交执行（同一任务串行：上轮没跑完就跳过，并留一条 skipped 记录，便于解释"这轮为什么没输出"） */
    private boolean dispatch(ScheduledJob job, String trigger) {
        if (!runtimeState.runningJobs().add(job.getId())) {
            log.warn("[SCHEDULED] 任务 {} 上一轮仍在执行，本轮跳过", job.getName());
            if ("scheduled".equals(trigger)) {
                executor.insertRun(new ScheduledJobExecutor.RunSpec(job, trigger, "skipped",
                        "上一轮仍在执行，本轮跳过", null, null, 1));
            }
            return false;
        }
        // execute=false=任务被丢弃且 lambda 永不执行：不回滚 runningJobs 的话 id 永久泄漏，
        // 该任务之后每轮都被判「上一轮仍在执行」直到重启，且丢弃不留任何执行记录
        if (!ThreadPoolManager.execute(() -> executor.runChain(job, trigger, 1))) {
            runtimeState.runningJobs().remove(job.getId());
            log.error("[SCHEDULED] 任务 {} 提交线程池被拒（队列满/池已关闭），本轮未派发", job.getName());
            if ("scheduled".equals(trigger)) {
                executor.insertRun(new ScheduledJobExecutor.RunSpec(job, trigger, "skipped",
                        "线程池繁忙，本轮未派发（下个周期照常触发）", null, null, 1));
            }
            return false;
        }
        return true;
    }

    void shutdownRetries() {
        runtimeState.shutdownRetries();
    }
}
