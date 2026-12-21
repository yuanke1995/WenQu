package com.wenqu.ai.service.goal;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.stereotype.Service;
import com.wenqu.ai.agent.goal.GoalContinuation;
import com.wenqu.ai.agent.goal.GoalErrorClass;
import com.wenqu.ai.agent.goal.GoalOutcome;
import com.wenqu.ai.agent.goal.GoalPhase;
import com.wenqu.ai.agent.goal.GoalProposal;
import com.wenqu.ai.agent.goal.GoalSettings;
import com.wenqu.ai.agent.goal.GoalVerdict;
import com.wenqu.ai.mapper.GoalMapper;
import com.wenqu.ai.mapper.GoalRoundMapper;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.model.GoalRound;
import com.wenqu.ai.service.chat.SteerQueueService;
import com.wenqu.ai.service.chat.TurnNotifyService;
import com.wenqu.ai.service.session.SessionEventService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 目标的终态与暂停写入（从 {@link GoalService} 抽出）。
 *
 * <p>这一族方法的共同点：都写「目标停下来了」这件事——完成、受阻、无进展、完成检查未确认、
 * 失败、用户取消。每条路径都要把同一组列写齐（status/phase/end_reason/outcome_json/ended_at/
 * next_run_at）并释放租约，少写一列就会让界面显示「进行中」却永远不再跑。
 *
 * <p>拆出来的理由：终态一旦写错就是「取消了还在产出」「失败了还在排队」这类线上事故，
 * 这组字段必须集中一处，由读代码的人一眼看全，而不是散落在调度与用户动作里。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GoalTerminalWriter {

    private static final int MAX_SUMMARY_CHARS = 2000;
    private static final int MAX_BLOCKED_CHARS = 1000;
    private static final int MAX_FAILURE_CHARS = 500;
    private static final int MAX_FACT_ITEM_CHARS = 200;

    private final GoalMapper goalMapper;
    private final GoalRoundMapper roundMapper;
    private final SessionEventService sessionEventService;
    private final TurnNotifyService turnNotify;
    private final SteerQueueService steerQueue;
    private final GoalSettings settings;

    /** 终态写入之后还要做的事（发帧、放租约），由 GoalService 注入，避免这里持有调度状态。 */
    public interface SideEffects {
        void emitState(Goal goal, com.wenqu.ai.engine.RunChannel channel);

        void releaseLease(Goal goal);
    }

    /** 核验通过的收尾载荷：目标/轮次/申请/核验结果 + 通道与副作用出口。 */
    public record CompleteCtx(Goal goal, GoalRound round, GoalProposal proposal, GoalVerdict verdict,
                              com.wenqu.ai.engine.RunChannel channel, SideEffects fx) {
    }

    /** 硬失败的收尾载荷：目标/状态/原因/详情 + 通道与副作用出口。 */
    public record FailCtx(Goal goal, String status, String reason, String detail,
                          com.wenqu.ai.engine.RunChannel channel, SideEffects fx) {
    }

    /** 证据核验通过：落 ACHIEVED 终态并通知（目标往往跑了几十分钟，人已不在屏幕前）。 */
    public void complete(CompleteCtx ctx) {
        Goal goal = ctx.goal();
        GoalRound round = ctx.round();
        GoalProposal proposal = ctx.proposal();
        GoalVerdict verdict = ctx.verdict();
        com.wenqu.ai.engine.RunChannel channel = ctx.channel();
        SideEffects fx = ctx.fx();
        LocalDateTime now = LocalDateTime.now();
        round.setStatus(GoalRound.SETTLED);
        round.setEndedAt(now);
        round.setSummary(GoalTexts.clip(proposal.getSummary(), MAX_SUMMARY_CHARS));
        roundMapper.updateById(round);

        GoalOutcome outcome = GoalOutcome.of("COMPLETED", "verified", proposal.getSummary());
        outcome.setEvidence(proposal.getEvidence());
        outcome.setRemaining(proposal.getRemaining());
        outcome.setVerifier(verdict.verifier());
        goal.setStatus(GoalService.ACHIEVED);
        goal.setPhase(GoalPhase.DONE);
        goal.setEndReason("achieved");
        goal.setBlockedReason(null);
        goal.setWaitingReason(null);
        goal.setOutcomeJson(outcome.toJson());
        goal.setEndedAt(now);
        goal.setNextRunAt(null);
        goalMapper.updateById(goal);
        fx.releaseLease(goal);
        appendOutcome(goal, outcome);
        fx.emitState(goal, channel);
        // 目标轮的「跑完了」由这里统一说话（见 TurnNotifyService 里那条 goal: 前缀判据）
        turnNotify.onGoalTerminal(goal, true, null);
        log.info("[GOAL] 目标完成: goal={} 共 {} 轮", goal.getId(), GoalTexts.nz(goal.getTurnCounter()));
    }

    /** 助手报告受阻：转暂停等人工补东西。 */
    public void pauseBlocked(Goal goal, String reason, com.wenqu.ai.engine.RunChannel channel,
                             SideEffects fx) {
        LocalDateTime now = LocalDateTime.now();
        GoalContinuation c = GoalTexts.continuationOf(goal);
        GoalOutcome outcome = GoalOutcome.of("BLOCKED", "blocked", reason);
        outcome.setRemaining(c.getGaps().isEmpty() ? c.getPlan() : c.getGaps());
        goal.setStatus(GoalService.PAUSED);
        goal.setPhase(GoalPhase.QUEUED);
        goal.setEndReason("blocked");
        goal.setBlockedReason(GoalTexts.clip(reason, MAX_BLOCKED_CHARS));
        goal.setWaitingReason(null);
        goal.setOutcomeJson(outcome.toJson());
        goal.setNextRunAt(null);
        goal.setEndedAt(now);
        goalMapper.updateById(goal);
        fx.releaseLease(goal);
        appendOutcome(goal, outcome);
        fx.emitState(goal, channel);
        // 受阻是要人补东西的：助手自己往下走不动了，等人回来给一句才能继续
        turnNotify.onGoalTerminal(goal, false, reason);
        log.info("[GOAL] 助手报告受阻，目标暂停: goal={} 原因={}", goal.getId(), reason);
    }

    public void pauseNoProgress(Goal goal, GoalContinuation c, com.wenqu.ai.engine.RunChannel channel,
                                SideEffects fx) {
        GoalOutcome outcome = GoalOutcome.of("FAILED", "no-progress",
                "连续 " + GoalTexts.nz(goal.getNoProgressRounds()) + " 轮没有新增事实/产物/计划进展");
        outcome.setRemaining(c.getGaps().isEmpty() ? c.getPlan() : c.getGaps());
        pause(goal, "no-progress", outcome, fx, channel);
        // 通知说人话：goal_submit、remaining 缺口是框架词汇，用户看得懂的是「连着几轮没往前走」
        turnNotify.onGoalTerminal(goal, false, "连着几轮没有新的进展");
        log.info("[GOAL] 连续无进展，目标暂停: goal={} 轮次={}",
                goal.getId(), GoalTexts.nz(goal.getNoProgressRounds()));
    }

    public void pauseCompletionUnconfirmed(Goal goal, GoalContinuation c,
                                           com.wenqu.ai.engine.RunChannel channel, SideEffects fx) {
        GoalOutcome outcome = GoalOutcome.of("FAILED", "completion-unconfirmed",
                "连续完成检查仍未提交 goal_submit，也没有给出 remaining 缺口");
        outcome.setRemaining(c.getGaps().isEmpty() ? c.getPlan() : c.getGaps());
        pause(goal, "completion-unconfirmed", outcome, fx, channel);
        turnNotify.onGoalTerminal(goal, false, "助手反复检查也没确认这件事做完了");
        log.info("[GOAL] 完成检查连续无结果，目标暂停: goal={} 检查次数={}",
                goal.getId(), c.getCompletionCheckCount());
    }

    /** 暂停到 QUEUED 阶段、带 outcome 的公共写法（no-progress 与 completion-unconfirmed 同形）。 */
    private void pause(Goal goal, String endReason, GoalOutcome outcome, SideEffects fx,
                       com.wenqu.ai.engine.RunChannel channel) {
        goal.setStatus(GoalService.PAUSED);
        goal.setPhase(GoalPhase.QUEUED);
        goal.setEndReason(endReason);
        goal.setNextRunAt(null);
        goal.setOutcomeJson(outcome.toJson());
        goalMapper.updateById(goal);
        fx.releaseLease(goal);
        appendOutcome(goal, outcome);
        fx.emitState(goal, channel);
    }

    /** 预算/核验类硬失败：落终态、写 Outcome、通知。 */
    public void fail(FailCtx ctx) {
        Goal goal = ctx.goal();
        String status = ctx.status();
        String reason = ctx.reason();
        String detail = ctx.detail();
        com.wenqu.ai.engine.RunChannel channel = ctx.channel();
        SideEffects fx = ctx.fx();
        GoalContinuation c = GoalTexts.continuationOf(goal);
        GoalOutcome outcome = GoalOutcome.of("FAILED", reason, detail);
        outcome.setRemaining(c == null ? List.of() : (c.getGaps().isEmpty() ? c.getPlan() : c.getGaps()));
        goal.setStatus(status);
        goal.setPhase(GoalPhase.DONE);
        goal.setEndReason(reason);
        goal.setBlockedReason(GoalTexts.clip(detail, MAX_BLOCKED_CHARS));
        goal.setOutcomeJson(outcome.toJson());
        goal.setEndedAt(LocalDateTime.now());
        goal.setNextRunAt(null);
        goalMapper.updateById(goal);
        fx.releaseLease(goal);
        appendOutcome(goal, outcome);
        fx.emitState(goal, channel);
        // detail 已经是给人看的那句（「轮次预算已用完（N 轮）」这种），reason 是内部档位词，别抄进通知
        turnNotify.onGoalTerminal(goal, false, detail);
        log.info("[GOAL] 目标终止: goal={} status={} reason={}", goal.getId(), status, reason);
    }

    /** 一轮异常收尾：可重试则退避重排，否则转暂停。 */
    public void handleFailure(Goal goal, GoalRound round, String failure,
                              com.wenqu.ai.engine.RunChannel channel, SideEffects fx) {
        GoalErrorClass cls = GoalErrorClass.of(failure);
        int attempt = GoalTexts.ni(goal.getAttempt()) + 1;
        GoalContinuation cont = GoalTexts.continuationOf(goal);
        if (cont != null) {
            trimFailedAttempts(cont, failure);
            cont.setUpdatedAt(LocalDateTime.now());
            goal.setContinuationJson(cont.toJson());
        }
        round.setStatus(GoalRound.FAILED);
        round.setErrorClass(cls.name());
        round.setEndedAt(LocalDateTime.now());
        round.setSummary(GoalTexts.clip(failure, MAX_SUMMARY_CHARS));
        roundMapper.updateById(round);
        goal.setAttempt(attempt);
        goal.setErrorClass(cls.name());
        int maxRetry = settings.maxRetries();
        if (cls.retryable() && attempt <= maxRetry) {
            long backoff = settings.retryDelaySeconds(attempt);
            goal.setStatus(GoalService.RUNNING);
            goal.setPhase(GoalPhase.QUEUED);
            goal.setEndReason(null);
            goal.setNextRunAt(LocalDateTime.now().plusSeconds(backoff));
            goalMapper.updateById(goal);
            fx.releaseLease(goal);
            fx.emitState(goal, channel);
            log.warn("[GOAL] 本轮失败（{}），{}s 后重试 {}/{}: goal={}",
                    cls, backoff, attempt, maxRetry, goal.getId());
            return;
        }
        GoalContinuation c = GoalTexts.continuationOf(goal);
        GoalOutcome outcome = GoalOutcome.of("FAILED", cls.name().toLowerCase(),
                "目标执行失败：" + GoalTexts.clip(failure, MAX_FAILURE_CHARS));
        outcome.setRemaining(c == null ? List.of() : c.getGaps());
        goal.setStatus(GoalService.PAUSED);
        goal.setPhase(GoalPhase.QUEUED);
        goal.setEndReason("turn-failed");
        goal.setBlockedReason(GoalTexts.clip(failure, MAX_BLOCKED_CHARS));
        goal.setOutcomeJson(outcome.toJson());
        goal.setNextRunAt(null);
        goalMapper.updateById(goal);
        fx.releaseLease(goal);
        appendOutcome(goal, outcome);
        fx.emitState(goal, channel);
        log.warn("[GOAL] 目标转暂停（{}）: goal={} {}", cls, goal.getId(), failure);
    }

    /** 用户取消/删除：落终态、写 Outcome、释放租约、收敛插话队列。 */
    public void finish(Goal goal, String status, String endReason,
                       com.wenqu.ai.engine.RunChannel channel, SideEffects fx) {
        goal.setStatus(status);
        goal.setPhase(GoalPhase.DONE);
        goal.setEndReason(endReason);
        goal.setEndedAt(LocalDateTime.now());
        goal.setNextRunAt(null);
        goal.setWaitingReason(null);
        String note = "cleared".equals(endReason) ? "目标记录已删除" : "目标已取消";
        GoalOutcome outcome = GoalOutcome.of("CANCELLED", endReason, note);
        goal.setOutcomeJson(outcome.toJson());
        goalMapper.updateById(goal);
        fx.releaseLease(goal);
        appendOutcome(goal, outcome);
        // 目标走到终态：还排着的插话没有「下一轮」可等了，当场收敛成可见的未送达，不留僵尸行
        try {
            steerQueue.dropAllPending(goal.getSessionId());
        } catch (RuntimeException e) {
            log.warn("[GOAL] 收敛插话队列失败 goal={}: {}", goal.getId(), e.getMessage());
        }
        fx.emitState(goal, channel);
        log.info("[GOAL] 目标终态: goal={} status={} reason={}", goal.getId(), status, endReason);
    }

    /** 失败尝试入续跑上下文（只留最近 MAX_LIST 条）。 */
    private static void trimFailedAttempts(GoalContinuation c, String failure) {
        List<String> list = c.getFailedAttempts();
        if (failure != null && !failure.isBlank()){ list.add(GoalTexts.clip(failure, MAX_FACT_ITEM_CHARS)); }
        while (list.size() > GoalContinuation.MAX_LIST){ list.remove(0); }
    }

    private void appendOutcome(Goal goal, GoalOutcome outcome) {
        sessionEventService.appendForGoal(goal, goal.getLastTurnId(), "deep_outcome", outcome.toJson());
    }
}
