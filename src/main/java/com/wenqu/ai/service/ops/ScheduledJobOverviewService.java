package com.wenqu.ai.service.ops;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.ScheduledJobMapper;
import com.wenqu.ai.model.ScheduledJob;
import com.wenqu.ai.model.ScheduledRun;
import com.wenqu.ai.vo.schedule.ScheduledJobOverviewVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 定时任务页头总览统计。
 */
@Component
@RequiredArgsConstructor
class ScheduledJobOverviewService {

    private final ScheduledJobMapper jobMapper;
    private final ScheduledJobViewAssembler viewAssembler;
    private final ScheduledJobRuntimeState runtimeState;

    /**
     * 页头总览：今天还要跑什么、最近稳不稳、哪几个需要处理。
     * <p>统计口径与列表卡面同源（都基于同一次执行记录扫描），避免页头说 90%、卡片点阵却是 5/7。
     */
    ScheduledJobOverviewVo overview(String uid) {
        List<ScheduledJob> jobs = jobMapper.selectList(new LambdaQueryWrapper<ScheduledJob>()
                .eq(ScheduledJob::getUid, uid)
                .eq(ScheduledJob::getDeleted, 0));
        Map<String, List<ScheduledRun>> runsByJob = viewAssembler.recentRuns(uid, jobs);
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime dayStart = LocalDate.now().atStartOfDay();
        LocalDateTime dayEnd = dayStart.plusDays(1);
        var runningJobs = runtimeState.runningJobs();

        int enabled = countEnabled(jobs);
        int running = countRunning(jobs, runningJobs);
        int todayDue = countTodayDue(jobs, dayEnd);
        LocalDateTime next = nextRun(jobs);
        int attention = countAttention(jobs, runsByJob, runningJobs);
        int todayRuns = countTodayRuns(jobs, runsByJob, dayStart, dayEnd);
        int[] week = weekStats(runsByJob, now.minusDays(7));
        int runs7d = week[0];
        int failed7d = week[1];
        int finished = week[1] + week[2];
        int rate = 0;
        if (finished > 0) {
            rate = Math.round(week[2] * 100f / finished);
        }
        return new ScheduledJobOverviewVo(jobs.size(), enabled, running, todayRuns, todayDue,
                runs7d, failed7d, finished == 0 ? null : rate, attention, ts(next));
    }

    private static boolean enabled(ScheduledJob job) {
        return Integer.valueOf(1).equals(job.getEnabled());
    }

    private int countEnabled(List<ScheduledJob> jobs) {
        int enabled = 0;
        for (ScheduledJob job : jobs) {
            if (enabled(job)) {
                enabled++;
            }
        }
        return enabled;
    }

    private int countRunning(List<ScheduledJob> jobs, java.util.Set<String> runningJobs) {
        int running = 0;
        for (ScheduledJob job : jobs) {
            if (runningJobs.contains(job.getId())) {
                running++;
            }
        }
        return running;
    }

    private int countTodayDue(List<ScheduledJob> jobs, LocalDateTime dayEnd) {
        int todayDue = 0;
        for (ScheduledJob job : jobs) {
            if (enabled(job) && job.getNextRunAt() != null && job.getNextRunAt().isBefore(dayEnd)) {
                todayDue++;
            }
        }
        return todayDue;
    }

    private LocalDateTime nextRun(List<ScheduledJob> jobs) {
        LocalDateTime next = null;
        for (ScheduledJob job : jobs) {
            next = earlierNext(job, next);
        }
        return next;
    }

    private LocalDateTime earlierNext(ScheduledJob job, LocalDateTime next) {
        if (job.getNextRunAt() == null || !enabled(job)) {
            return next;
        }
        if (next == null || job.getNextRunAt().isBefore(next)) {
            return job.getNextRunAt();
        }
        return next;
    }

    private int countAttention(List<ScheduledJob> jobs, Map<String, List<ScheduledRun>> runsByJob,
                               java.util.Set<String> runningJobs) {
        int attention = 0;
        for (ScheduledJob job : jobs) {
            List<ScheduledRun> runs = runsByJob.getOrDefault(job.getId(), List.of());
            boolean live = runningJobs.contains(job.getId());
            if (needsAttention(runs, live)) {
                attention++;
            }
        }
        return attention;
    }

    private boolean needsAttention(List<ScheduledRun> runs, boolean live) {
        var h = viewAssembler.healthOf(runs, live);
        return h.consecutiveFailures() >= 2
                || (!runs.isEmpty() && "failed".equals(runs.get(0).getStatus()));
    }

    private int countTodayRuns(List<ScheduledJob> jobs, Map<String, List<ScheduledRun>> runsByJob,
                               LocalDateTime dayStart, LocalDateTime dayEnd) {
        int todayRuns = 0;
        for (ScheduledJob job : jobs) {
            for (ScheduledRun run : runsByJob.getOrDefault(job.getId(), List.of())) {
                if (isTodayRun(run, dayStart, dayEnd)) {
                    todayRuns++;
                }
            }
        }
        return todayRuns;
    }

    private boolean isTodayRun(ScheduledRun run, LocalDateTime dayStart, LocalDateTime dayEnd) {
        LocalDateTime at = run.getStartedAt() == null ? run.getCreateTime() : run.getStartedAt();
        return at != null && !at.isBefore(dayStart) && at.isBefore(dayEnd)
                && !"running".equals(run.getStatus());
    }

    private int[] weekStats(Map<String, List<ScheduledRun>> runsByJob, LocalDateTime cutoff) {
        int runs7d = 0;
        int failed7d = 0;
        int succeeded7d = 0;
        for (List<ScheduledRun> runs : runsByJob.values()) {
            for (ScheduledRun run : runs) {
                LocalDateTime at = run.getCreateTime() == null ? run.getStartedAt() : run.getCreateTime();
                if (at == null || at.isBefore(cutoff)) {
                    continue;
                }
                runs7d++;
                if ("failed".equals(run.getStatus())) {
                    failed7d++;
                } else if ("succeeded".equals(run.getStatus())) {
                    succeeded7d++;
                }
            }
        }
        return new int[] {runs7d, failed7d, succeeded7d};
    }

    private static String ts(LocalDateTime t) {
        return t == null ? null : t.toString();
    }
}
