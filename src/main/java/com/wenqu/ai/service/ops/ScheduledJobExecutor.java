package com.wenqu.ai.service.ops;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.concurrent.RejectedExecutionException;
import org.springframework.stereotype.Component;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.mapper.ScheduledJobMapper;
import com.wenqu.ai.mapper.ScheduledRunMapper;
import com.wenqu.ai.mapper.SessionMapper;
import com.wenqu.ai.model.Notification;
import com.wenqu.ai.model.ScheduledJob;
import com.wenqu.ai.model.ScheduledRun;
import com.wenqu.ai.thread.ThreadPoolManager;
import com.wenqu.ai.service.chat.ChatService;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.org.NotificationService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.chat.CollectingSseEmitter;
import com.wenqu.ai.service.chat.TurnSource;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 定时任务单次执行链：问答调用、状态收口、失败重试与终态通知。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class ScheduledJobExecutor {

    /** run.answer 摘录长度（列表预览用） */
    private static final int ANSWER_PREVIEW = 1000;
    /** 失败重试的边界：次数与间隔都要有上限，否则一个坏任务能长时间占住线程 */
    private static final int MAX_RETRIES_CAP = 5;
    private static final int MIN_RETRY_INTERVAL_SEC = 10;
    private static final int MAX_RETRY_INTERVAL_SEC = 3600;
    /** 单任务超时边界 */
    private static final int MIN_TIMEOUT_SEC = 30;
    private static final int MAX_TIMEOUT_SEC = 86_400;
    /** 通知偏好 */
    private static final String NOTIFY_ALL = "all";
    private static final String NOTIFY_FAILURE = "failure";
    private static final String NOTIFY_NONE = "none";

    private final ScheduledJobMapper jobMapper;
    private final ScheduledRunMapper runMapper;
    private final ConfigService configService;
    private final ChatService chatService;
    private final SessionService sessionService;
    private final SessionMapper sessionMapper;
    private final NotificationService notificationService;
    private final ScheduledJobRuntimeState runtimeState;

    /**
     * 执行链：跑第 attempt 次；失败且还有重试额度时把下一棒交给延迟队列（重试期间任务仍占 runningJobs）。
     * <p>只有最终终态才发通知——重试中途发一遍失败、重试成功再发一遍完成，会让人以为失败了两次。
     */
    void runChain(ScheduledJob job, String trigger, int attempt) {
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
                handedOff = scheduleNextAttempt(fresh, trigger, attempt, maxRetries);
            }
            if (!handedOff) {
                notifyRunOutcome(fresh, run);
            }
        } catch (Exception e) {
            log.error("[SCHEDULED] 任务「{}」执行链异常：{}", job.getName(), e.getMessage(), e);
        } finally {
            if (!handedOff) {
                runtimeState.runningJobs().remove(job.getId());
            }
        }
    }

    private boolean scheduleNextAttempt(ScheduledJob fresh, String trigger, int attempt, int maxRetries) {
        int configured = fresh.getRetryIntervalSec() == null ? 60 : fresh.getRetryIntervalSec();
        int delay = Math.max(MIN_RETRY_INTERVAL_SEC, Math.min(configured, MAX_RETRY_INTERVAL_SEC));
        final int nextAttempt = attempt + 1;
        final ScheduledJob target = fresh;
        try {
            runtimeState.scheduleRetry(() -> {
                if (!ThreadPoolManager.execute(() -> runChain(target, trigger, nextAttempt))) {
                    runtimeState.runningJobs().remove(target.getId());
                    log.error("[SCHEDULED] 任务「{}」重试派发被拒（线程池满），已停止重试", target.getName());
                }
            }, delay);
            log.info("[SCHEDULED] 任务「{}」第 {} 次尝试失败，{} 秒后重试（最多 {} 次）",
                    fresh.getName(), attempt, delay, maxRetries);
            return true;
        } catch (RejectedExecutionException e) {
            log.warn("[SCHEDULED] 任务「{}」重试调度被拒，按最终失败收口：{}", fresh.getName(), e.getMessage());
            return false;
        }
    }

    /**
     * 跑一轮：懒创建结果会话 → 用收集型通道调问答流水线 → 等结束 → 记录状态。
     * <p>归属身份走参数（{@code userId}）而不是 {@code RequestUser}——流水线跑在独立线程池里，
     * 那里没有请求上下文（这是既有事实，网页问答同理）。
     */
    private ScheduledRun executeAttempt(ScheduledJob job, String trigger, int attempt) {
        long t0 = System.currentTimeMillis();
        ScheduledRun run = insertRun(new RunSpec(job, trigger, "running", null, null, null, attempt));
        try {
            String sessionId = resolveSession(job);
            run.setSessionId(sessionId);
            runMapper.updateById(run);
            int timeoutMs = timeoutMsOf(job);
            awaitAnswer(job, sessionId, run, timeoutMs);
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

    private String resolveSession(ScheduledJob job) {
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
        if (job.getWorkspaceId() != null && !job.getWorkspaceId().isBlank()) {
            sessionMapper.update(null,
                    new LambdaUpdateWrapper<com.wenqu.ai.model.Session>()
                            .eq(com.wenqu.ai.model.Session::getId, sessionId)
                            .set(com.wenqu.ai.model.Session::getWorkspaceId, job.getWorkspaceId()));
        }
        return sessionId;
    }

    private int timeoutMsOf(ScheduledJob job) {
        return job.getTimeoutSec() != null && job.getTimeoutSec() > 0
                ? Math.max(MIN_TIMEOUT_SEC, Math.min(job.getTimeoutSec(), MAX_TIMEOUT_SEC)) * 1000
                : Math.max(30_000, configService.getInt("scheduled.timeoutMs", 3_600_000));
    }

    private void awaitAnswer(ScheduledJob job, String sessionId, ScheduledRun run, int timeoutMs) {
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
    }

    /**
     * 终态站内通知（对齐 notifyRunOutcome 模式；create 旁路语义，失败不影响收口）：
     * 执行全程在后台线程，归属人不在现场——成功告知「结果已就绪」（答案在结果会话里），
     * 失败告知原因。skipped 是「上轮还在跑」的过程说明，落了执行记录即可，不发通知。
     * <p>按任务的通知偏好过滤：all=完成和失败，failure=仅失败，none=不通知。
     */
    private void notifyRunOutcome(ScheduledJob job, ScheduledRun run) {
        String pref = job.getNotifyOn() == null ? NOTIFY_ALL : job.getNotifyOn();
        if (NOTIFY_NONE.equals(pref)) {
            return;
        }
        String status = run.getStatus();
        String sid = run.getSessionId();
        int attempt = run.getAttempt() == null ? 1 : run.getAttempt();
        if ("succeeded".equals(status)) {
            notifySucceeded(job, sid, attempt, pref);
        } else if ("failed".equals(status)) {
            notifyFailed(job, run, sid, attempt);
        }
    }

    private void notifySucceeded(ScheduledJob job, String sid, int attempt, String pref) {
        if (NOTIFY_FAILURE.equals(pref)) {
            return;
        }
        String title = attempt > 1
                ? "定时任务「" + job.getName() + "」重试后完成"
                : "定时任务「" + job.getName() + "」执行完成";
        String body = attempt > 1
                ? "第 " + attempt + " 次尝试成功，本轮结果已写入结果会话，点击查看。"
                : "本轮结果已写入结果会话，点击查看。";
        notificationService.create(new NotificationService.NotifyCmd(job.getUid(),
                Notification.TYPE_SCHEDULE_DONE, title, body, sid == null ? null : "session", sid));
    }

    private void notifyFailed(ScheduledJob job, ScheduledRun run, String sid, int attempt) {
        String reason = run.getError() == null ? "执行异常，详情见执行历史。" : run.getError();
        if (attempt > 1) {
            reason = reason + "（已尝试 " + attempt + " 次）";
        }
        notificationService.create(new NotificationService.NotifyCmd(job.getUid(),
                Notification.TYPE_SCHEDULE_FAILED,
                "定时任务「" + job.getName() + "」执行失败",
                reason,
                sid == null ? null : "session", sid, "job:" + job.getId(), null));
    }

    /** 任务到期停用通知：只在不是「不通知」时发；到期是生命周期事件，不是失败 */
    void notifyExpired(ScheduledJob job) {
        String pref = job.getNotifyOn() == null ? NOTIFY_ALL : job.getNotifyOn();
        if (NOTIFY_NONE.equals(pref)) {
            return;
        }
        notificationService.create(new NotificationService.NotifyCmd(job.getUid(),
                Notification.TYPE_SCHEDULE_EXPIRED,
                "定时任务「" + job.getName() + "」已到期停用",
                "已到达设定的到期时间，任务自动停用；需要继续运行请修改到期时间并重新启用。",
                job.getSessionId() == null ? null : "session", job.getSessionId(),
                // 与失败通知分开去重：同一任务「失败过」和「到期停用」是两件事，合并会只剩一条错类型
                "job-expired:" + job.getId(), null));
    }

    record RunSpec(ScheduledJob job, String trigger, String status,
                   String error, String answer, String sessionId, int attempt) {
    }

    ScheduledRun insertRun(RunSpec spec) {
        ScheduledJob job = spec.job();
        String trigger = spec.trigger();
        String status = spec.status();
        String error = spec.error();
        String answer = spec.answer();
        String sessionId = spec.sessionId();
        int attempt = spec.attempt();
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

    private static String trimTo(String s, int max) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max);
    }
}
