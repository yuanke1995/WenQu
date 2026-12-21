package com.wenqu.ai.service.goal;

import com.wenqu.ai.agent.goal.GoalContinuation;
import com.wenqu.ai.agent.goal.GoalErrorClass;
import com.wenqu.ai.agent.goal.GoalPhase;
import com.wenqu.ai.agent.goal.GoalPromptBuilder;
import com.wenqu.ai.agent.goal.GoalSettings;
import com.wenqu.ai.mapper.GoalMapper;
import com.wenqu.ai.mapper.GoalRoundMapper;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.model.GoalRound;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 目标轮的起跑（从 {@link GoalService} 抽出）。
 *
 * <p>顺序全部有理由，改一处就会出事：
 * <ol>
 *   <li><b>先抢会话轮锁再建轮次行</b>：抢不到说明用户轮正在这条会话里答着，自动轮让位；
 *       先建行再发现抢不到，就会留下一条 RUNNING 轮次行白占轮号（线上那条「取消后仍起跑」就是这么来的）。</li>
 *   <li><b>进展指纹在开跑前落一次</b>：收尾时比较它，判断这一轮到底有没有新增事实/产物/计划。</li>
 *   <li><b>提交失败不改轮次状态</b>：交给 {@code onRoundSettled} 统一收口——那边只处理 RUNNING 的轮，
 *       先改 FAILED 会让失败被静默吞掉、目标卡在 EXECUTING。</li>
 * </ol>
 *
 * <p>拆出来的理由：起跑是「抢锁—建行—提交—失败回收」一条完整事务，与调度判定和用户动作都不是一回事。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GoalRoundLauncher {

    private static final long GATE_RETRY_SECONDS = 2L;

    private final GoalMapper goalMapper;
    private final GoalRoundMapper roundMapper;
    private final GoalPromptBuilder promptBuilder;
    private final GoalSettings settings;

    /** 一轮收口的结果参数包（供 Host.onRoundSettled 传递）。 */
    public record RoundSettled(String sessionId, String userId, String turnId, long machineMs,
                               int toolCalls, com.wenqu.ai.engine.RunChannel channel, String answer,
                               boolean healthy, boolean stopped, String failure) {
    }

    /** 起跑需要 GoalService 提供的动作（锁、驱动、收尾、预算提示）。 */
    public interface Host {
        /** 续跑驱动（volatile 字段，每次起轮现取；null=尚未绑定）。 */
        GoalService.GoalTurnDriver driver();

        void releaseLease(Goal goal);

        boolean acquireSession(String sessionId);

        void releaseSession(String sessionId);

        void markContinueFailed(Goal goal, String reason);

        void fail(Goal goal, String status, String reason, String detail,
                  com.wenqu.ai.engine.RunChannel channel);

        void onRoundSettled(RoundSettled settled);

        String budgetNote(Goal goal);

        int leaseSeconds();
    }

    /**
     * 起一轮（已持有目标锁）。
     * <p>抢不到会话锁时把下一轮时间推到 2 秒后并放租约：让位不消耗轮号，下一拍调度器重抢。
     */
    public void launchLocked(Host host, Goal goal) {
        GoalService.GoalTurnDriver driver = host.driver();
        if (driver == null) {
            host.markContinueFailed(goal, "续跑驱动未绑定");
            return;
        }
        GoalContinuation c = GoalTexts.continuationOf(goal);
        int n = Math.max(GoalTexts.ni(goal.getTurnCounter()), roundMapper.maxN(goal.getId())) + 1;
        int max = GoalSettings.MAX_ROUNDS;
        if (n > max) {
            host.fail(goal, GoalService.FAILED, "budget",
                    "轮次预算已用完（" + max + " 轮）；未完成项见任务状态", null);
            return;
        }
        if (!host.acquireSession(goal.getSessionId())) {
            goal.setPhase(GoalPhase.QUEUED);
            goal.setNextRunAt(LocalDateTime.now().plusSeconds(GATE_RETRY_SECONDS));
            goalMapper.updateById(goal);
            host.releaseLease(goal);
            log.info("[GOAL] 会话正被用户轮占用，目标轮让位重试: goal={}", goal.getId());
            return;
        }
        boolean handedOff = false;
        boolean recovery = GoalPhase.RECOVERING.equals(goal.getPhase());
        boolean completionCheck = c.isCompletionCheck();
        RoundPlan plan = new RoundPlan(goal, c, n, max, recovery, completionCheck);
        String input = prepareContext(plan, host);
        String turnId = GoalService.GOAL_TURN_ID_PREFIX + goal.getId() + ":" + n;
        LocalDateTime now = LocalDateTime.now();
        insertRound(plan, turnId, input, now);
        markGoalRunning(plan, turnId, now, host);
        log.info("[GOAL] 起第 {} 轮: goal={} recovery={} completionCheck={}",
                n, goal.getId(), recovery, completionCheck);
        try {
            driver.continueTurn(goal, input, n);
            // 正常路径：锁的归属交给跟随循环收尾释放（见引擎 startFollowing 的 finally）
            handedOff = true;
        } catch (RuntimeException e) {
            log.warn("[GOAL] 目标轮提交失败: goal={} n={} {}", goal.getId(), n, e.toString());
            // 不要把轮次先改成 FAILED 再交给 onRoundSettled——那边只处理 RUNNING 的轮，
            // 先改状态会让失败被静默吞掉、目标卡在 EXECUTING。交给它统一收口。
            GoalRound round = roundMapper.byTurnId(turnId);
            if (round != null) {
                round.setErrorClass(GoalErrorClass.UNKNOWN.name());
                round.setSummary(e.getMessage());
            }
            host.onRoundSettled(new RoundSettled(goal.getSessionId(), goal.getUserId(), turnId,
                    0, 0, null, "", false, false, e.getMessage()));
        } finally {
            if (!handedOff){ host.releaseSession(goal.getSessionId()); }
        }
    }

    /** 本轮起跑计划：目标、续跑状态、轮号/预算与恢复/完成检查标记。 */
    private record RoundPlan(Goal goal, GoalContinuation c, int n, int max,
                             boolean recovery, boolean completionCheck) {
    }

    /** 进展指纹落一次、算提示词（完成检查轮走另一份模板）。 */
    private String prepareContext(RoundPlan plan, Host host) {
        Goal goal = plan.goal();
        GoalContinuation c = plan.c();
        c.setProgressHash(GoalTexts.progressHash(c));
        c.setNoProgressRounds(GoalTexts.ni(goal.getNoProgressRounds()));
        c.setUpdatedAt(LocalDateTime.now());
        return plan.completionCheck()
                ? promptBuilder.completionCheckPrompt(goal, c, plan.n(), plan.max())
                : promptBuilder.roundPrompt(new com.wenqu.ai.agent.goal.GoalPromptBuilder.RoundInput(
                        goal, c, plan.n(), plan.max(), host.budgetNote(goal), plan.recovery()));
    }

    private void insertRound(RoundPlan plan, String turnId, String input, LocalDateTime now) {
        Goal goal = plan.goal();
        GoalRound round = new GoalRound();
        round.setGoalId(goal.getId());
        round.setN(plan.n());
        round.setStatus(GoalRound.RUNNING);
        round.setTurnId(turnId);
        round.setLeaseOwner(goal.getLeaseOwner());
        round.setInputHash(GoalTexts.sha256(input));
        round.setPrompt(input);
        round.setStartedAt(now);
        round.setUsedTokens(0L);
        round.setUsedMs(0L);
        round.setUsedToolCalls(0);
        round.setCreatedAt(now);
        roundMapper.insert(round);
    }

    private void markGoalRunning(RoundPlan plan, String turnId, LocalDateTime now, Host host) {
        Goal goal = plan.goal();
        goal.setTurnCounter(plan.n());
        goal.setStatus(GoalService.RUNNING);
        goal.setPhase(plan.completionCheck() ? GoalPhase.COMPLETION_CHECK : GoalPhase.EXECUTING);
        goal.setNextRunAt(null);
        goal.setEndReason(null);
        goal.setWaitingReason(null);
        goal.setLastTurnId(turnId);
        if (goal.getFirstTurnId() == null){ goal.setFirstTurnId(turnId); }
        if (goal.getStartedAt() == null){ goal.setStartedAt(now); }
        goal.setContinuationJson(plan.c().toJson());
        goal.setLeaseUntil(now.plusSeconds(host.leaseSeconds()));
        goal.setHeartbeatAt(now);
        goalMapper.updateById(goal);
    }
}
