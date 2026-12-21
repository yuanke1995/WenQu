package com.wenqu.ai.service.goal;

import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import com.wenqu.ai.agent.goal.GoalContinuation;
import com.wenqu.ai.agent.goal.GoalErrorClass;
import com.wenqu.ai.agent.goal.GoalPhase;
import com.wenqu.ai.agent.goal.GoalProposal;
import com.wenqu.ai.agent.goal.GoalSettings;
import com.wenqu.ai.agent.goal.GoalVerdict;
import com.wenqu.ai.agent.goal.GoalVerifier;
import com.wenqu.ai.engine.RunChannel;
import com.wenqu.ai.mapper.GoalMapper;
import com.wenqu.ai.mapper.GoalRoundMapper;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.model.GoalRound;
import com.wenqu.ai.service.agents.ArtifactService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 目标轮收尾的状态迁移（从 {@link GoalService#onRoundSettled} 抽出）。
 *
 * <p>这是目标模式里最长的一段判定：一轮跑完之后，要按「终态/暂停/用户停止/失败/完成申请/
 * 完成检查/有进展/无进展」七档决定目标是收尾、重排还是暂停，并同步轮次行、用量、续跑上下文。
 * 顺序与判据都敏感——先判终态再判暂停、先记用量再判预算、验证失败写回缺口再排下一轮。
 *
 * <p>拆出来的理由：原方法 280 行、嵌套四层，任何一档改动都要在整段里找落点；
 * 抽成独立协作者后「一轮怎么收尾」只在这里成立，GoalService 只保留调度与用户动作。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GoalRoundSettler {

    private static final int MAX_SUMMARY_CHARS = 2000;

    private final GoalMapper goalMapper;
    private final GoalRoundMapper roundMapper;
    private final GoalVerifier verifier;
    private final GoalSettings settings;
    private final ArtifactService artifactService;
    private final GoalTerminalWriter terminalWriter;

    /** 收尾过程中需要 GoalService 做的动作（发帧、放租约、读目标）。 */
    public interface Host {
        Goal get(String goalId);

        void emitState(Goal goal, RunChannel channel);

        void releaseLease(Goal goal);

        /** 收尾写入之后要做的两件事（终态写口的动作回填）。 */
        GoalTerminalWriter.SideEffects fx();

        /** 用户轮收尾后接上目标（轮次行不存在时用）。 */
        void onUserTurnEnd(String sessionId, String userId, String endedTurnId);

        /** 目标的互斥锁（与暂停/取消/继续同一把，收尾必须与它们串行）。 */
        java.util.concurrent.locks.ReentrantLock lockFor(String id);
    }

    /** 一轮收尾的入口参数包（不含收尾协作者内部重读的轮次行/目标）。 */
    public record SettleInput(String sessionId, String userId, String turnId, long machineMs,
                              int toolCalls, RunChannel channel, String answer,
                              boolean healthy, boolean stopped, String failure) {
    }

    /** 一轮收尾的上下文包：settle 入口的全部入参 + 持锁后重读的轮次行/目标，收尾各档共用。 */
    public record SettleCtx(Host host, String sessionId, String userId, String turnId,
                             long machineMs, int toolCalls, RunChannel channel, String answer,
                             boolean healthy, boolean stopped, String failure,
                             GoalRound round, Goal goal) {
        SettleCtx with(GoalRound round, Goal goal) {
            return new SettleCtx(host, sessionId, userId, turnId, machineMs, toolCalls, channel,
                    answer, healthy, stopped, failure, round, goal);
        }

        SettleCtx withGoal(Goal goal) {
            return new SettleCtx(host, sessionId, userId, turnId, machineMs, toolCalls, channel,
                    answer, healthy, stopped, failure, round, goal);
        }
    }

    /**
     * 一轮跑完的收尾入口（实现口径见类注释）。
     *
     * @param healthy false=这一轮没正常收尾（failure 里是原因）
     * @param stopped 用户主动叫停
     */
    public void settle(SettleCtx entry) {
        String turnId = entry.turnId();
        if (turnId == null || turnId.isBlank()){ return; }
        Host host = entry.host();
        GoalRound round = roundMapper.byTurnId(turnId);
        if (round == null) {
            // 用户自己的轮：只处理「让位后自动接上」，不碰目标轮次。
            if (!GoalTexts.isGoalTurn(turnId)){ host.onUserTurnEnd(entry.sessionId(), entry.userId(), turnId); }
            return;
        }
        Goal goal = host.get(round.getGoalId());
        if (goal == null){ return; }
        synchronized (host.lockFor(goal.getId())) {
            GoalRound freshRound = roundMapper.byTurnId(turnId);
            SettleCtx ctx = entry.with(freshRound, goal);
            settleLocked(ctx);
        }
    }

    /** 单条目标的收尾（持锁后执行）：重读目标与轮次，再按七档判定。 */
    private void settleLocked(SettleCtx ctx) {
        Goal goal = reload(ctx.goal().getId());
        GoalRound round = roundMapper.byTurnId(ctx.turnId());
        if (round == null || !GoalRound.RUNNING.equals(round.getStatus())){ return; }
        SettleCtx c = ctx.with(round, goal);
        // fencing：租约被新实例接管后，旧实例迟到的回调不能把状态写回去。
        if (isStaleOwner(round, goal)){ return; }
        // 用户删除/预算终止/核验完成之后，迟到的轮终回调不得把终态覆盖回去。
        if (GoalService.TERMINAL.contains(goal.getStatus())) {
            closeRound(round, LocalDateTime.now(), null);
            c.host().releaseLease(goal);
            return;
        }
        // 用户已经暂停/让位/目标在等审批：轮终只把轮次收掉，不改用户刚定下的目标状态。
        // 不加这一道，被 interrupt 的那一轮会以「失败」回来把 preempted 覆盖成 turn-failed。
        if (GoalService.PAUSED.equals(goal.getStatus())) {
            closePausedRound(c);
            return;
        }
        settleRunning(c);
    }

    /** 目标仍在推进：记账 → 停止/失败/完成申请/无申请四档。 */
    private void settleRunning(SettleCtx ctx) {
        LocalDateTime now = LocalDateTime.now();
        long tokens = tokensSince(ctx.sessionId(), ctx.round(), now);
        accumulateUsage(ctx, now, tokens);
        if (ctx.stopped()) {
            settleStopped(ctx.host(), ctx.round(), ctx.goal(), ctx.channel());
            return;
        }
        if (!ctx.healthy()) {
            ctx.round().setStatus(GoalRound.FAILED);
            roundMapper.updateById(ctx.round());
            terminalWriter.handleFailure(ctx.goal(), ctx.round(),
                    ctx.failure() == null ? "本轮未正常收尾" : ctx.failure(), ctx.channel(), ctx.host().fx());
            return;
        }
        ctx.round().setStatus(GoalRound.SETTLED);
        GoalContinuation c = GoalTexts.continuationOf(ctx.goal());
        GoalProposal proposal = proposalOf(ctx.goal(), ctx.round(), c, ctx.answer());
        if (proposal != null && proposal.isBlocked()) {
            roundMapper.updateById(ctx.round());
            if (proposal.getRemaining() != null){ c.getGaps().addAll(proposal.getRemaining()); }
            ctx.goal().setContinuationJson(c.toJson());
            terminalWriter.pauseBlocked(ctx.goal(), proposal.getBlockedReason(), ctx.channel(), ctx.host().fx());
            return;
        }
        if (proposal != null) {
            roundMapper.updateById(ctx.round());
            settleWithProposal(ctx, proposal);
            return;
        }
        settleWithoutProposal(ctx, c, now);
    }

    /** 旧实例迟到的回调：轮次行的租约主已换人。 */
    private static boolean isStaleOwner(GoalRound round, Goal goal) {
        if (round.getLeaseOwner() == null || goal.getLeaseOwner() == null){ return false; }
        if (round.getLeaseOwner().equals(goal.getLeaseOwner())){ return false; }
        log.warn("[GOAL] 忽略过期执行者的轮终回调: goal={} roundOwner={} currentOwner={}",
                goal.getId(), round.getLeaseOwner(), goal.getLeaseOwner());
        return true;
    }

    /** 目标已暂停：轮次收掉、用量记账，不动目标状态。 */
    private void closePausedRound(SettleCtx ctx) {
        Host host = ctx.host();
        String sessionId = ctx.sessionId();
        GoalRound round = ctx.round();
        Goal goal = ctx.goal();
        long machineMs = ctx.machineMs();
        int toolCalls = ctx.toolCalls();
        LocalDateTime pausedAt = LocalDateTime.now();
        long pausedTokens = round.getStartedAt() == null ? 0
                : goalMapper.sumTokensBetween(sessionId, round.getStartedAt(), pausedAt);
        round.setStatus(GoalRound.SETTLED);
        round.setEndedAt(pausedAt);
        round.setSummary("目标已暂停，轮次收尾");
        round.setUsedTokens(pausedTokens);
        round.setUsedMs(Math.max(0L, machineMs));
        round.setUsedToolCalls(Math.max(0, toolCalls));
        goal.setUsedTokens(GoalTexts.nz(goal.getUsedTokens()) + pausedTokens);
        goal.setUsedMs(GoalTexts.nz(goal.getUsedMs()) + Math.max(0L, machineMs));
        goal.setUsedToolCalls((int) GoalTexts.nz(goal.getUsedToolCalls()) + Math.max(0, toolCalls));
        roundMapper.updateById(round);
        goalMapper.updateById(goal);
        host.releaseLease(goal);
        host.emitState(goal, null);
    }

    private void closeRound(GoalRound round, LocalDateTime at, String summary) {
        round.setStatus(GoalRound.SETTLED);
        round.setEndedAt(at);
        if (summary != null){ round.setSummary(summary); }
        roundMapper.updateById(round);
    }

    private long tokensSince(String sessionId, GoalRound round, LocalDateTime now) {
        return round.getStartedAt() == null ? 0
                : goalMapper.sumTokensBetween(sessionId, round.getStartedAt(), now);
    }

    /** 把这一轮的用量记进轮次行与目标（token/时长/工具调用/轮号）。 */
    private void accumulateUsage(SettleCtx ctx, LocalDateTime now, long tokens) {
        Goal goal = ctx.goal();
        GoalRound round = ctx.round();
        long ms = Math.max(0L, ctx.machineMs());
        int tools = Math.max(0, ctx.toolCalls());
        round.setEndedAt(now);
        round.setUsedTokens(tokens);
        round.setUsedMs(ms);
        round.setUsedToolCalls(tools);
        round.setSummary(GoalTexts.clip(ctx.answer(), MAX_SUMMARY_CHARS));
        if (!ctx.healthy()){ round.setErrorClass(GoalErrorClass.of(ctx.failure()).name()); }
        goal.setUsedTurns((int) GoalTexts.nz(goal.getUsedTurns()) + 1);
        goal.setUsedMs(GoalTexts.nz(goal.getUsedMs()) + ms);
        goal.setUsedToolCalls((int) GoalTexts.nz(goal.getUsedToolCalls()) + tools);
        goal.setUsedTokens(GoalTexts.nz(goal.getUsedTokens()) + tokens);
        goal.setLastTurnId(ctx.turnId());
        if (goal.getFirstTurnId() == null){ goal.setFirstTurnId(ctx.turnId()); }
    }

    /** 用户叫停：轮次收尾、目标转暂停（ACTIVE 才动，已被用户改过的状态不覆盖）。 */
    private void settleStopped(Host host, GoalRound round, Goal goal, RunChannel channel) {
        round.setStatus(GoalRound.SETTLED);
        round.setSummary("用户停止");
        roundMapper.updateById(round);
        if (GoalService.ACTIVE.contains(goal.getStatus())) {
            goal.setStatus(GoalService.PAUSED);
            goal.setPhase(GoalPhase.QUEUED);
            goal.setEndReason("stopped");
            goal.setNextRunAt(null);
            goal.setOutcomeJson(com.wenqu.ai.agent.goal.GoalOutcome
                    .of("CANCELLED", "stopped", "用户停止目标").toJson());
        }
        goalMapper.updateById(goal);
        host.releaseLease(goal);
        host.emitState(goal, channel);
    }

    /**
     * 模型没调 goal_submit，但按旧约定写了 marker。只当成「申请」，仍要过 Verifier。
     */
    private GoalProposal proposalOf(Goal goal, GoalRound round, GoalContinuation c, String answer) {
        GoalProposal proposal = GoalProposal.fromJson(round.getProposalJson());
        if (proposal != null){ return proposal; }
        String blocked = GoalTexts.declaresBlocked(answer);
        if (blocked != null) {
            GoalProposal p = new GoalProposal();
            p.setBlocked(true);
            p.setBlockedReason(blocked);
            return p;
        }
        if (!GoalTexts.declaresDone(answer)){ return null; }
        GoalProposal p = new GoalProposal();
        p.setSummary(GoalTexts.stripMarkers(answer));
        collectArtifacts(goal, c);
        for (String a : c.getArtifacts()) {
            p.getEvidence().add(new GoalProposal.Item(
                    com.wenqu.ai.model.GoalEvidence.KIND_ARTIFACT, a, "自动收集的产物"));
        }
        return p;
    }

    /** 有完成申请：核验通过则达成，不通过写回缺口并排下一轮（超上限转失败）。 */
    private void settleWithProposal(SettleCtx ctx, GoalProposal proposal) {
        Host host = ctx.host();
        GoalRound round = ctx.round();
        Goal goal = ctx.goal();
        RunChannel channel = ctx.channel();
        GoalVerdict verdict;
        try {
            verdict = verifier.verify(goal, proposal, GoalTexts.ni(round.getN()));
        } catch (Exception e) {
            // 核验器自身异常不能把这一轮连同消息落库一起打挂：按缺口处理，下一轮可重试。
            log.warn("[GOAL] 完成申请核验异常: goal={} {}", goal.getId(), e.toString());
            verdict = GoalVerdict.fail(List.of("证据核验过程异常：" + e.getMessage()),
                    "verifier-error", "wenqu-goal-verifier-v1");
        }
        if (verdict.passed()) {
            terminalWriter.complete(new GoalTerminalWriter.CompleteCtx(
                    goal, round, proposal, verdict, channel, host.fx()));
            return;
        }
        // 验证失败不是结束，是新的 Observation：缺口写回续跑上下文，下一轮修。
        GoalContinuation c = GoalTexts.continuationOf(goal);
        c.getGaps().clear();
        c.getGaps().addAll(verdict.gaps());
        if (proposal.getRemaining() != null){ c.getGaps().addAll(proposal.getRemaining()); }
        c.setForceReplan(false);
        c.setCompletionCheck(false);
        c.setCompletionCheckCount(0);
        c.setUpdatedAt(LocalDateTime.now());
        goal.setContinuationJson(c.toJson());
        goal.setStatus(GoalService.RUNNING);
        goal.setPhase(GoalPhase.QUEUED);
        goal.setEndReason(null);
        goal.setErrorClass(null);
        int verifyAttempts = GoalTexts.ni(goal.getAttempt()) + 1;
        goal.setAttempt(verifyAttempts);
        if (verifyAttempts >= settings.maxVerifyFailures()) {
            terminalWriter.fail(new GoalTerminalWriter.FailCtx(goal, GoalService.FAILED, "verification-failed",
                    "连续 " + verifyAttempts + " 次完成申请未通过证据核验", channel, host.fx()));
            return;
        }
        goal.setNextRunAt(LocalDateTime.now().plusSeconds(settings.nextRoundDelaySeconds()));
        goal.setOutcomeJson(null);
        goalMapper.updateById(goal);
        host.releaseLease(goal);
        host.emitState(goal, channel);
        log.info("[GOAL] 完成申请未通过，排下一轮补缺口: goal={} gaps={} 第 {} 次",
                goal.getId(), verdict.gaps().size(), verifyAttempts);
    }

    /** 没有完成申请：先看完成检查触发点，再按进展/预算继续。 */
    private void settleWithoutProposal(SettleCtx ctx, GoalContinuation c, LocalDateTime now) {
        Host host = ctx.host();
        GoalRound round = ctx.round();
        Goal goal = ctx.goal();
        RunChannel channel = ctx.channel();
        String answer = ctx.answer();
        Set<String> beforeArtifacts = new LinkedHashSet<>(c.getArtifacts());
        boolean progressed = applyProgress(goal, c, round);
        Set<String> newArtifacts = new LinkedHashSet<>(c.getArtifacts());
        newArtifacts.removeAll(beforeArtifacts);
        roundMapper.updateById(round);

        String budget = hardBudgetExceeded(goal);
        if (budget != null) {
            terminalWriter.fail(new GoalTerminalWriter.FailCtx(
                    goal, GoalService.FAILED, "budget", budget, channel, host.fx()));
            return;
        }
        // 与搬迁前同一形状的 if / else-if：完成检查轮收尾后若判为「未完成」，直接进补缺口，
        // 不再评估「交付未提交」那一支（那是另一条触发路径，不能叠加）。
        if (c.isCompletionCheck()) {
            if (afterCompletionCheck(ctx, c, now)){ return; }
        } else if (scheduleCompletionCheck(ctx, c, now, newArtifacts, channel)) {
            return;
        }
        continueOrPause(ctx, c, now, progressed);
    }

    /**
     * 完成检查轮收尾：gaps 非空=明确未完成（转补缺口轮）；否则再检查一次或暂停。
     *
     * @return true=已经处理并返回（调用方不再往下走）
     */
    private boolean afterCompletionCheck(SettleCtx ctx, GoalContinuation c, LocalDateTime now) {
        Host host = ctx.host();
        Goal goal = ctx.goal();
        RunChannel channel = ctx.channel();
        int checks = c.getCompletionCheckCount() + 1;
        c.setCompletionCheckCount(checks);
        // 触发检查时 gaps 一定为空；所以检查轮收尾只要 gaps 非空，就是模型通过
        // goal_note(remaining) 明确回答了"还没完成"。不能用"本轮前后有没有变化"判断：
        // goal_note 是在轮内写入的，收尾时读到的已经是写后的值。
        if (!c.getGaps().isEmpty()) {
            c.setCompletionCheck(false);
            c.setCompletionCheckCount(0);
            log.info("[GOAL] 完成检查回答未完成，进入补缺口轮: goal={} remaining={}",
                    goal.getId(), c.getGaps().size());
            return false;
        }
        int maxChecks = settings.maxCompletionChecks();
        if (checks >= maxChecks) {
            goal.setContinuationJson(c.toJson());
            terminalWriter.pauseCompletionUnconfirmed(goal, c, channel, host.fx());
            return true;
        }
        c.setCompletionCheck(true);
        requeue(ctx, c, now, GoalPhase.COMPLETION_CHECK);
        log.info("[GOAL] 完成检查未得到提交/缺口，再检查一次: goal={} {}/{}",
                goal.getId(), checks, maxChecks);
        return true;
    }

    /**
     * 交付了产物、回答也像完成，但没提交：给一次便宜的确认机会，不直接判完成。
     * 产物存在 ≠ 目标满足（初稿/骨架也会产出），所以只触发检查，不自动 ACHIEVED。
     *
     * @return true=已排检查轮
     */
    private boolean scheduleCompletionCheck(SettleCtx ctx, GoalContinuation c, LocalDateTime now,
                                            Set<String> newArtifacts, RunChannel channel) {
        if (newArtifacts.isEmpty() || !c.getGaps().isEmpty() || !GoalTexts.declaresDelivery(ctx.answer())) {
            return false;
        }
        c.setCompletionCheck(true);
        c.setCompletionCheckCount(0);
        requeue(ctx, c, now, GoalPhase.COMPLETION_CHECK);
        log.info("[GOAL] 交付未提交，排完成检查轮: goal={} artifacts={}",
                ctx.goal().getId(), newArtifacts.size());
        return true;
    }

    /** 按进展继续：有进展清计数，连续无进展 3 轮转暂停。 */
    private void continueOrPause(SettleCtx ctx, GoalContinuation c, LocalDateTime now, boolean progressed) {
        Host host = ctx.host();
        GoalRound round = ctx.round();
        Goal goal = ctx.goal();
        RunChannel channel = ctx.channel();
        if (progressed) {
            goal.setNoProgressRounds(0);
            goal.setLastProgressAt(now);
            goal.setAttempt(0);
            goal.setRecoveryCount(0);
            c.setNoProgressRounds(0);
            c.setForceReplan(false);
            c.setCompletionCheckCount(0);
        } else {
            int noProgress = GoalTexts.ni(goal.getNoProgressRounds()) + 1;
            goal.setNoProgressRounds(noProgress);
            c.setNoProgressRounds(noProgress);
            c.setForceReplan(noProgress >= 2);
            if (noProgress >= 3) {
                goal.setContinuationJson(c.toJson());
                terminalWriter.pauseNoProgress(goal, c, channel, host.fx());
                return;
            }
        }
        c.setCompletionCheck(false);
        requeue(ctx, c, now, GoalPhase.QUEUED);
        log.info("[GOAL] 第 {} 轮收尾，排下一轮: goal={} progress={}",
                round.getN(), goal.getId(), progressed);
    }

    /** 排下一轮：写续跑上下文、状态回 RUNNING/QUEUED、释放租约并告知界面。 */
    private void requeue(SettleCtx ctx, GoalContinuation c, LocalDateTime now, String phase) {
        Host host = ctx.host();
        Goal goal = ctx.goal();
        RunChannel channel = ctx.channel();
        c.setUpdatedAt(now);
        goal.setContinuationJson(c.toJson());
        goal.setStatus(GoalService.RUNNING);
        goal.setPhase(phase);
        goal.setEndReason(null);
        goal.setErrorClass(null);
        goal.setNextRunAt(now.plusSeconds(settings.nextRoundDelaySeconds()));
        goalMapper.updateById(goal);
        host.releaseLease(goal);
        host.emitState(goal, channel);
    }

    private boolean applyProgress(Goal goal, GoalContinuation c, GoalRound round) {
        String before = c.getProgressHash();
        int artifactsBefore = c.getArtifacts().size();
        collectArtifacts(goal, c);
        int artifactsAdded = c.getArtifacts().size() - artifactsBefore;
        String after = GoalTexts.progressHash(c);
        c.setProgressHash(after);
        boolean changed = before == null || !before.equals(after);
        if (artifactsAdded > 0){ changed = true; }
        return changed;
    }

    private void collectArtifacts(Goal goal, GoalContinuation c) {
        try {
            var artifacts = artifactService.listBySession(goal.getUserId(), goal.getSessionId(),
                    goal.getStartedAt());
            for (var a : artifacts) {
                if (a.getFilename() != null){ c.getArtifacts().add(a.getFilename()); }
            }
            c.normalized();
        } catch (Exception e) {
            log.warn("[GOAL] 产物收集失败 goal={}: {}", goal.getId(), e.getMessage());
        }
    }

    private static String hardBudgetExceeded(Goal goal) {
        if (GoalTexts.nz(goal.getTurnCounter()) >= GoalSettings.MAX_ROUNDS) {
            return "轮次预算已用完（" + GoalSettings.MAX_ROUNDS + " 轮）";
        }
        return null;
    }

    private Goal reload(String goalId) {
        Goal fresh = GoalTexts.normalize(goalMapper.selectById(goalId));
        if (fresh == null){ throw new IllegalArgumentException("目标不存在"); }
        return fresh;
    }

}
