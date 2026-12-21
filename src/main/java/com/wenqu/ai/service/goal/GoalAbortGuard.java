package com.wenqu.ai.service.goal;

import com.wenqu.ai.agent.goal.GoalPhase;
import com.wenqu.ai.agentx.FrameworkSessions;
import com.wenqu.ai.mapper.GoalMapper;
import com.wenqu.ai.mapper.GoalRoundMapper;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.model.GoalRound;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 目标轮的「叫停」判定与中断（从 {@link GoalService} 抽出）。
 *
 * <p>叫停是两条判据的合取：进程内标记（取消/暂停当场置）与库里的第一手事实（轮次行状态 +
 * 目标阶段）。两者缺一都会出错——只看内存标记，跨副本/重启后旧轮会继续交付；
 * 只看库，取消与起跑赛跑的那个窗口（轮次行还没建）会漏判。
 *
 * <p>拆出来的理由：这套判据被引擎侧的收尾/跟随/落库三处调用，任何一处放宽都会让
 * 「取消了还产出东西」重演；集中一处才能一眼看全，也才好在 {@link GoalService} 之外单独测。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GoalAbortGuard {

    private static final long ABORT_RECHECK_MS = 1000L;

    /** 已叫停的轮：turnId → 置标记时刻（兜底清理 1 小时前的条目）。 */
    private final Map<String, Long> abortedTurns = new ConcurrentHashMap<>();
    /** 跨副本/重启的兜底复查节流：turnId → 上次查库时刻。 */
    private final Map<String, Long> abortRecheckedAt = new ConcurrentHashMap<>();

    private final GoalMapper goalMapper;
    private final GoalRoundMapper roundMapper;
    private final FrameworkSessions sessions;

    /** 把一轮标记为叫停（取消/暂停当场置）。 */
    void markTurnAborted(String turnId) {
        if (turnId == null || turnId.isBlank()){ return; }
        long now = System.currentTimeMillis();
        if (abortedTurns.size() > 512) {
            // 兜底清理：取消后从未起跑的轮不会再有收尾回调来摘标记
            abortedTurns.entrySet().removeIf(e -> now - e.getValue() > 3_600_000L);
            abortRecheckedAt.entrySet().removeIf(e -> now - e.getValue() > 3_600_000L);
        }
        abortedTurns.put(turnId, now);
        log.info("[GOAL] 目标轮已标记为叫停: turn={}", turnId);
    }

    /** 把目标「当前这一轮」标记为叫停：优先认在飞的轮次行，没有则退回目标上的 last_turn_id。 */
    void markRunningRoundAborted(Goal goal) {
        GoalRound running = roundMapper.runningOf(goal.getId());
        String turnId = running != null && running.getTurnId() != null
                ? running.getTurnId() : goal.getLastTurnId();
        markTurnAborted(turnId);
    }

    /**
     * 这一轮真的收场了，摘掉叫停标记。
     * <p>不能放在 {@code onRoundSettled} 里清：那里早于收尾的产物结算与落库，
     * 提前清掉会让「已叫停的一轮」又把产物交付出去（线上「取消了还产出东西」正是这条路径）。
     */
    public void clearTurnAbort(String turnId) {
        if (turnId == null || turnId.isBlank()){ return; }
        abortedTurns.remove(turnId);
        abortRecheckedAt.remove(turnId);
    }

    /**
     * 这一轮目标轮是不是已经被叫停（应当尽快退出、不再产生任何交付）。
     * <p>判据两段：进程内标记（取消/暂停当场置）→ 每 {@value #ABORT_RECHECK_MS}ms 读一次库
     * （跨副本与重启兜底）：目标不在 ACTIVE、或阶段已不是执行中，即视为叫停。
     * <p>非目标轮恒为 false：用户轮有自己的停止把手，不走这条。
     */
    public boolean goalTurnAborted(String turnId) {
        if (!GoalTexts.isGoalTurn(turnId)){ return false; }
        if (abortedTurns.containsKey(turnId)){ return true; }
        long now = System.currentTimeMillis();
        Long last = abortRecheckedAt.get(turnId);
        if (last != null && now - last < ABORT_RECHECK_MS){ return false; }
        abortRecheckedAt.put(turnId, now);
        Goal fresh = reloadQuietly(GoalTexts.goalIdOfTurn(turnId));
        if (fresh == null) {
            // 目标已不存在：没有再继续的理由，按叫停处理（否则这条轮会跑完再交付）
            abortedTurns.put(turnId, now);
            return true;
        }
        // 先看轮次行：它才是「这一轮还在不在跑」的第一手事实。
        // 只看目标阶段会把「刚收完尾、正在核验/排下一轮」误判成叫停——线上就是这么把两轮产物
        // 在收尾时全丢了的（20:24/20:27 两条「已被叫停，丢弃本轮产物交付」）。
        GoalRound round = roundMapper.byTurnId(turnId);
        boolean aborted = judgeAborted(fresh, round);
        if (aborted){ abortedTurns.put(turnId, now); }
        return aborted;
    }

    private boolean judgeAborted(Goal goal, GoalRound round) {
        if (round == null) {
            // 轮次行还没建：只有目标已经是终态/被删才算叫停（取消与起跑赛跑的那个窗口）
            return GoalService.CANCELLED.equals(goal.getStatus());
        }
        if (GoalRound.INTERRUPTED.equals(round.getStatus())){ return true; }
        if (GoalRound.RUNNING.equals(round.getStatus())) {
            return !(GoalService.ACTIVE.contains(goal.getStatus()) && isExecutingPhase(goal.getPhase()));
        }
        // SETTLED / FAILED：这一轮是正常收尾，产物该交付
        return GoalService.CANCELLED.equals(goal.getStatus());
    }

    private static boolean isExecutingPhase(String phase) {
        return GoalPhase.EXECUTING.equals(phase) || GoalPhase.COMPLETION_CHECK.equals(phase);
    }

    private Goal reloadQuietly(String goalId) {
        try {
            return GoalTexts.normalize(goalMapper.selectById(goalId));
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 打断正在跑的目标轮（停止/删除/让位用户时）。实例不在本进程时静默跳过。 */
    void interruptRunningGoalTurn(Goal goal) {
        try {
            io.agentscope.harness.agent.session.AgentSession session =
                    sessions.peek(goal.getUserId(), goal.getSessionId());
            if (session != null){ session.interrupt(); }
        } catch (Exception e) {
            log.warn("[GOAL] 打断目标轮失败: goal={} {}", goal.getId(), e.getMessage());
        }
    }

    /** 结束前把在飞的那一轮收掉：打断执行、把轮标记为 INTERRUPTED（终态只写一次）。 */
    void interruptRunningRound(Goal goal) {
        markRunningRoundAborted(goal);
        GoalRound running = roundMapper.runningOf(goal.getId());
        if (running == null){ return; }
        interruptRunningGoalTurn(goal);
        running.setStatus(GoalRound.INTERRUPTED);
        running.setEndedAt(LocalDateTime.now());
        roundMapper.updateById(running);
    }
}
