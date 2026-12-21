package com.wenqu.ai.service.goal;

import com.wenqu.ai.agent.goal.GoalErrorClass;
import com.wenqu.ai.agent.goal.GoalOutcome;
import com.wenqu.ai.agent.goal.GoalPhase;
import com.wenqu.ai.agent.goal.GoalSettings;
import com.wenqu.ai.engine.RunChannel;
import com.wenqu.ai.mapper.GoalMapper;
import com.wenqu.ai.mapper.GoalRoundMapper;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.model.GoalRound;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 目标租约的抢占、续租与崩溃恢复（从 {@link GoalService} 抽出）。
 *
 * <p>这一族操作全部围绕「这一条目标现在归谁」：条件 UPDATE 抢租约、周期续租、
 * 过期租约对账后恢复或转暂停、收尾遗留（next_run_at 空且无租约）重新入队。
 * 判据一旦放宽，就会出现两个副本同时跑同一条目标、或者一条目标永远卡在「待恢复」。
 *
 * <p>拆出来的理由：调度侧的失败处理是 best-effort（单条失败不能拖垮整批），与用户动作的
 * fail-loud 相反；两者混在一个类里时，失败口径很容易被互相带偏。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GoalLeaseReclaimer {

    private final GoalMapper goalMapper;
    private final GoalRoundMapper roundMapper;
    private final GoalSettings settings;

    /** 恢复/入队之后要做的动作（发帧、放租约、加锁），由 GoalService 注入。 */
    public interface Host {
        void emitState(Goal goal, RunChannel channel);

        void releaseLease(Goal goal);

        void releaseLease(String goalId, String owner);

        ReentrantLock lockFor(String id);

        Goal reload(String goalId);
    }

    /** 抢一批可调度的目标（条件 UPDATE，affected=1 才算抢到）。 */
    public List<Goal> claimReady(String owner, int limit) {
        return goalMapper.ready(limit).stream()
                .filter(g -> goalMapper.claim(g.getId(), owner, settings.leaseSeconds()) == 1)
                .toList();
    }

    /** 续租：调度器每跳续一次，进程卡住时租约自然过期。 */
    public void renewLeases(String owner) {
        goalMapper.renewLeases(owner, settings.leaseSeconds());
    }

    /**
     * 回收过期租约：崩溃/换副本后，把「有人拿着租约但心跳断了」的目标重新接管。
     * <p>执行中的轮先标 INTERRUPTED 再排下一轮；连续恢复超过阈值转 PAUSED，
     * 避免一个坏目标把预算烧在重跑上。
     */
    public void recoverExpiredLeases(Host host, String owner) {
        for (Goal g : goalMapper.expiredLeases(50)) {
            if (owner.equals(g.getLeaseOwner())){ continue; }
            if (goalMapper.claimExpired(g.getId(), owner, settings.leaseSeconds()) != 1){ continue; }
            try {
                recoverOne(host, g.getId());
            } catch (Exception e) {
                log.warn("[GOAL] 过期租约恢复失败: goal={} {}", g.getId(), e.toString());
                host.releaseLease(g.getId(), owner);
            }
        }
        requeueStranded(host);
    }

    /** 收尾没写完状态：next_run_at 空、租约也空。把它们重新排到「现在」。 */
    private void requeueStranded(Host host) {
        for (Goal g : goalMapper.stranded(50)) {
            synchronized (host.lockFor(g.getId())) {
                Goal fresh = host.reload(g.getId());
                if (!GoalService.ACTIVE.contains(fresh.getStatus()) || fresh.getNextRunAt() != null){ continue; }
                if (isMissingContinuation(fresh)) {
                    // 缺续跑上下文时不能自动重跑：那等于让模型从零再猜一遍。
                    // 如实转「待恢复」，用户点继续时再从 objective 建 Continuation。
                    markOrphaned(fresh);
                    goalMapper.updateById(fresh);
                    host.emitState(fresh, null);
                    log.info("[GOAL] 目标缺续跑上下文，转待恢复: goal={}", fresh.getId());
                    continue;
                }
                fresh.setNextRunAt(LocalDateTime.now());
                goalMapper.updateById(fresh);
                log.info("[GOAL] 收尾遗留目标重新入队: goal={}", fresh.getId());
            }
        }
    }

    private static boolean isMissingContinuation(Goal goal) {
        return goal.getContinuationJson() == null || goal.getContinuationJson().isBlank();
    }

    /** 转「待恢复」：状态/原因/错误档一组列同写，界面才不会把它当成可调度目标。 */
    private static void markOrphaned(Goal goal) {
        goal.setStatus(GoalService.PAUSED);
        goal.setPhase(GoalPhase.QUEUED);
        goal.setEndReason("orphaned");
        goal.setBlockedReason("目标缺少续跑上下文，已停下等确认");
        goal.setErrorClass(GoalErrorClass.ORPHANED.name());
        goal.setNextRunAt(null);
    }

    private void recoverOne(Host host, String goalId) {
        synchronized (host.lockFor(goalId)) {
            Goal goal = host.reload(goalId);
            if (!GoalService.ACTIVE.contains(goal.getStatus())) {
                host.releaseLease(goal);
                return;
            }
            GoalRound running = roundMapper.runningOf(goalId);
            if (isExecuting(goal.getPhase()) || running != null) {
                if (running != null){ recordInterrupted(goal, running); }
                if (!advanceRecovery(host, goal)){ return; }
            } else {
                goal.setNextRunAt(LocalDateTime.now());
                goalMapper.updateById(goal);
            }
            host.releaseLease(goal);
            host.emitState(goal, null);
        }
    }

    private static boolean isExecuting(String phase) {
        return GoalPhase.EXECUTING.equals(phase)
                || GoalPhase.COMPLETION_CHECK.equals(phase)
                || GoalPhase.VERIFYING.equals(phase)
                || GoalPhase.RECOVERING.equals(phase);
    }

    /** 崩溃轮收尾：token 也要记进预算（不记的话恢复后的账会比实际成本小一截）。 */
    private void recordInterrupted(Goal goal, GoalRound running) {
        LocalDateTime interruptedAt = LocalDateTime.now();
        long interruptedTokens = running.getStartedAt() == null ? 0
                : goalMapper.sumTokensBetween(goal.getSessionId(), running.getStartedAt(), interruptedAt);
        running.setUsedTokens(interruptedTokens);
        running.setStatus(GoalRound.INTERRUPTED);
        running.setEndedAt(interruptedAt);
        running.setSummary("执行中断（租约过期）");
        roundMapper.updateById(running);
        goal.setUsedTokens(GoalTexts.nz(goal.getUsedTokens()) + interruptedTokens);
        goal.setUsedTurns((int) GoalTexts.nz(goal.getUsedTurns()) + 1);
        goal.setLastTurnId(running.getTurnId());
        if (goal.getFirstTurnId() == null){ goal.setFirstTurnId(running.getTurnId()); }
        if (interruptedTokens > 0) {
            log.info("[GOAL] 中断轮补记 token: goal={} round={} tokens={}",
                    goal.getId(), running.getN(), interruptedTokens);
        }
    }

    /**
     * 恢复计数 +1：超阈值转「待恢复」并返回 false；否则状态回 RECOVERING、排到「现在」。
     */
    private boolean advanceRecovery(Host host, Goal goal) {
        int recoveries = GoalTexts.ni(goal.getRecoveryCount()) + 1;
        goal.setRecoveryCount(recoveries);
        if (recoveries > settings.maxRecoveries()) {
            goal.setStatus(GoalService.PAUSED);
            goal.setPhase(GoalPhase.QUEUED);
            goal.setEndReason("orphaned");
            goal.setBlockedReason("连续执行中断，已停下等人工确认");
            goal.setErrorClass(GoalErrorClass.ORPHANED.name());
            goal.setNextRunAt(null);
            goal.setOutcomeJson(GoalOutcome.of("FAILED", "orphaned",
                    "连续执行中断，已停下等人工确认").toJson());
            goalMapper.updateById(goal);
            host.releaseLease(goal);
            host.emitState(goal, null);
            return false;
        }
        goal.setStatus(GoalService.RUNNING);
        goal.setPhase(GoalPhase.RECOVERING);
        goal.setEndReason(null);
        goal.setErrorClass(GoalErrorClass.ORPHANED.name());
        goal.setNextRunAt(LocalDateTime.now());
        goalMapper.updateById(goal);
        log.warn("[GOAL] 检测到执行中断，准备恢复: goal={} 第 {} 次", goal.getId(), recoveries);
        return true;
    }
}
