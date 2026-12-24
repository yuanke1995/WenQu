package com.wenqu.ai.service.ops;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.ScheduledRunMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.Workspace;
import com.wenqu.ai.model.ScheduledJob;
import com.wenqu.ai.model.ScheduledRun;
import com.wenqu.ai.vo.schedule.ScheduledJobHealthVo;
import com.wenqu.ai.vo.schedule.ScheduledJobVo;
import com.wenqu.ai.vo.schedule.ScheduledRunVo;
import com.wenqu.ai.service.workspace.WorkspaceService;
import lombok.RequiredArgsConstructor;

/**
 * 定时任务视图装配：最近执行、工作区名、健康度与 VO 映射。
 */
@Component
@RequiredArgsConstructor
class ScheduledJobViewAssembler {

    /** 单任务保留的执行记录条数（与保留天数共同生效） */
    private static final int RUN_KEEP_PER_JOB = 100;
    /** 健康度/最近一次状态一次拉取的上限（个人资产默认上限 20 个任务，够覆盖每任务 100 条） */
    private static final int RUN_SCAN_LIMIT = 2000;
    private static final String NOTIFY_ALL = "all";

    private final ScheduledRunMapper runMapper;
    private final WorkspaceService projectService;
    private final ScheduledJobBodyApplier bodyApplier;

    /** 一次拉取本用户所有任务的最近执行记录，按任务分组；避免列表逐卡查一次（N+1） */
    Map<String, List<ScheduledRun>> recentRuns(String uid, List<ScheduledJob> jobs) {
        if (jobs == null || jobs.isEmpty()) {
            return Map.of();
        }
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

    /** 任务归属的工作区名（列表展示 chip 用）；按 workspaceId 去重查询 */
    Map<String, String> workspaceNames(List<ScheduledJob> jobs) {
        Map<String, String> out = new HashMap<>();
        for (ScheduledJob job : jobs) {
            String pid = job.getWorkspaceId();
            if (pid == null || pid.isBlank() || out.containsKey(pid)) {
                continue;
            }
            Workspace p = projectService.byId(pid);
            out.put(pid, p == null ? null : p.getName());
        }
        return out;
    }

    Health healthOf(List<ScheduledRun> runs, boolean live) {
        LocalDateTime cutoff = LocalDateTime.now().minusDays(7);
        int runs7d = countRunsWithin(runs, live, cutoff);
        int failed7d = countFailedWithin(runs, live, cutoff);
        int succeeded = countStatus(runs, live, "succeeded");
        int failed = countStatus(runs, live, "failed");
        int consecutive = consecutiveFailures(runs, live);
        List<String> recent = recentStatuses(runs, live);
        int finished = succeeded + failed;
        Integer rate = finished == 0 ? null : Math.round(succeeded * 100f / finished);
        return new Health(runs7d, failed7d, rate, consecutive, recent);
    }

    private static String effectiveStatus(ScheduledRun run, boolean live) {
        String status = run.getStatus();
        // 没有活线程兜着的 running 视为失败：与卡片上「上次失败」的口径一致
        if (!live && "running".equals(status)) {
            return "failed";
        }
        return status;
    }

    private static LocalDateTime runTime(ScheduledRun run) {
        return run.getCreateTime() == null ? run.getStartedAt() : run.getCreateTime();
    }

    private static int countRunsWithin(List<ScheduledRun> runs, boolean live, LocalDateTime cutoff) {
        int count = 0;
        for (ScheduledRun run : runs) {
            LocalDateTime at = runTime(run);
            if (at != null && !at.isBefore(cutoff)) {
                count++;
            }
        }
        return count;
    }

    private static int countFailedWithin(List<ScheduledRun> runs, boolean live, LocalDateTime cutoff) {
        int count = 0;
        for (ScheduledRun run : runs) {
            LocalDateTime at = runTime(run);
            if (at != null && !at.isBefore(cutoff) && "failed".equals(effectiveStatus(run, live))) {
                count++;
            }
        }
        return count;
    }

    private static int countStatus(List<ScheduledRun> runs, boolean live, String status) {
        int count = 0;
        for (ScheduledRun run : runs) {
            if (status.equals(effectiveStatus(run, live))) {
                count++;
            }
        }
        return count;
    }

    private static int consecutiveFailures(List<ScheduledRun> runs, boolean live) {
        int consecutive = 0;
        boolean counting = true;
        for (ScheduledRun run : runs) {
            String status = effectiveStatus(run, live);
            if (counting && !"running".equals(status)) {
                if ("failed".equals(status)) {
                    consecutive++;
                } else {
                    counting = false;
                }
            }
        }
        return consecutive;
    }

    private static List<String> recentStatuses(List<ScheduledRun> runs, boolean live) {
        List<String> recent = new ArrayList<>(7);
        for (ScheduledRun run : runs) {
            if (recent.size() < 7) {
                recent.add(effectiveStatus(run, live));
            }
        }
        return recent;
    }

    /**
     * 任务视图：实体字段 + 上次执行明细 + 近 7 天健康度。
     * <p>{@code runs == null} 表示这条路径不带执行态（新建/更新/启停的回包），此时两字段不出现。
     */
    ScheduledJobVo toVo(ScheduledJob job, Map<String, String> workspaceNames, List<ScheduledRun> runs,
                        Set<String> runningJobs) {
        Agent agent = job.getAgentId() == null ? null : bodyApplier.resolveAgent(job.getAgentId());
        boolean live = runningJobs.contains(job.getId());
        return new ScheduledJobVo(
                job.getWorkspaceId() == null ? "" : job.getWorkspaceId(),
                job.getWorkspaceId() == null ? null : workspaceNames.get(job.getWorkspaceId()),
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
                live,
                ts(job.getNextRunAt()),
                ts(job.getLastRunAt()),
                job.getSessionId(),
                ts(job.getCreateTime()),
                lastRunVo(job, runs, runningJobs),
                healthVo(healthOf(runs, live)));
    }

    /** 上次执行明细（重启残留的 running 行按失败呈现，不改库）。 */
    ScheduledRunVo lastRunVo(ScheduledJob job, List<ScheduledRun> runs, Set<String> runningJobs) {
        ScheduledRun last = runs.isEmpty() ? null : runs.get(0);
        if (last == null) {
            return null;
        }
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
    static ScheduledRunVo runVo(ScheduledRun run) {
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

    private static String ts(LocalDateTime t) {
        return t == null ? null : t.toString();
    }

    record Health(int runs7d, int failed7d, Integer successRate7d,
                  int consecutiveFailures, List<String> recentRuns) {
    }
}
