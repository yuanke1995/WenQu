package com.wenqu.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.agent.goal.GoalContinuation;
import com.wenqu.ai.agent.goal.GoalOutcome;
import com.wenqu.ai.agent.goal.GoalPhase;
import com.wenqu.ai.agent.goal.GoalSettings;
import com.wenqu.ai.agentx.FrameworkSessions;
import com.wenqu.ai.mapper.GoalEvidenceMapper;
import com.wenqu.ai.mapper.GoalMapper;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.model.GoalEvidence;
import com.wenqu.ai.vo.goal.GoalBudgetVo;
import com.wenqu.ai.vo.goal.GoalEventVo;
import com.wenqu.ai.vo.goal.GoalEvidenceItemVo;
import com.wenqu.ai.vo.goal.GoalOutcomeVo;
import com.wenqu.ai.vo.goal.GoalPendingVo;
import com.wenqu.ai.vo.goal.GoalVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Set;

/**
 * 目标的只读视图模型（从 {@link GoalService} 抽出）。
 *
 * <p>右栏、目标条、{@code deep_state} 帧共用同一份视图，因此「什么算在跑」「什么算待恢复」
 * 只能在这里判一次。拆出来的理由：这几个判据是纯读 + 时间比较，与状态迁移（写库、租约、
 * 中断）是两套关注点；混在一个类里时，改视图会被误当成改状态机。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GoalViewAssembler {

    private final GoalMapper goalMapper;
    private final GoalEvidenceMapper evidenceMapper;
    private final GoalSettings settings;
    private final FrameworkSessions sessions;

    /**
     * 前端视图模型（右栏、目标条、deep_state 帧共用同一份）。
     * <p>phase/stale/budget/outcome/evidenceCount/lastEventId：前端据此区分「在跑」「等审批」
     * 「进程挂了待恢复」「证据核验通过」——不再靠 status 一档猜。
     */
    public GoalVo view(Goal goal) {
        GoalContinuation c = GoalTexts.continuationOf(goal);
        return new GoalVo(
                goal.getId(),
                goal.getStatus(),
                goal.getPhase(),
                c == null ? null : c.getStage(),
                goal.getObjective(),
                goal.getObjectiveVersion(),
                GoalTexts.nz(goal.getTurnCounter()),
                GoalSettings.MAX_ROUNDS,
                hintOf(goal),
                goal.getEndReason(),
                goal.getBlockedReason(),
                goal.getWaitingReason(),
                goal.getErrorClass(),
                GoalTexts.nz(goal.getAttempt()),
                GoalTexts.nz(goal.getNoProgressRounds()),
                isLive(goal),
                isStale(goal),
                goal.getFirstTurnId() == null ? "" : goal.getFirstTurnId(),
                goal.getLastTurnId() == null ? "" : goal.getLastTurnId(),
                goal.getLastEventId(),
                GoalTexts.iso(goal.getNextRunAt()),
                budgetView(goal),
                outcomeOf(goal),
                evidenceCount(goal.getId()),
                GoalTexts.iso(goal.getCreatedAt()),
                GoalTexts.iso(goal.getStartedAt()),
                GoalTexts.iso(goal.getEndedAt()));
    }

    private String hintOf(Goal goal) {
        if (!GoalService.PAUSED.equals(goal.getStatus()) && !GoalService.FAILED.equals(goal.getStatus())) {
            return null;
        }
        if ("blocked".equals(goal.getEndReason()) || "round-limit".equals(goal.getEndReason())) return null;
        return GoalCopy.pausedHint(goal.getEndReason());
    }

    private boolean isLive(Goal goal) {
        if (!GoalService.ACTIVE.contains(goal.getStatus())) return false;
        if (isStale(goal)) return false;
        return sessions.peek(goal.getUserId(), goal.getSessionId()) != null;
    }

    /** 进程还在但心跳停了 / 队列排太久：让 UI 说「待恢复」，而不是永远「进行中」。 */
    boolean isStale(Goal goal) {
        if (!GoalService.ACTIVE.contains(goal.getStatus())) return false;
        // 本进程里还有这条会话的常驻实例 = 这一轮有人跟，不判 stale（长轮次里内存里的
        // heartbeatAt 可能早就旧了，拿它判会把正常在跑的目标显示成「待恢复」）。
        if (sessions.peek(goal.getUserId(), goal.getSessionId()) != null) return false;
        LocalDateTime now = LocalDateTime.now();
        if (isExecutingPhase(goal.getPhase())) {
            LocalDateTime beat = goal.getHeartbeatAt();
            return beat == null || beat.plusSeconds(settings.heartbeatStaleSeconds()).isBefore(now);
        }
        if (goal.getNextRunAt() == null && goal.getLeaseOwner() == null) {
            // 既没有下一轮时间、也没有人持租约：收尾没写完或调度器停了，界面应说「待恢复」。
            return true;
        }
        if (goal.getNextRunAt() != null && goal.getLeaseOwner() == null) {
            return goal.getNextRunAt().plusSeconds(settings.staleGraceSeconds()).isBefore(now);
        }
        return false;
    }

    private static boolean isExecutingPhase(String phase) {
        return GoalPhase.EXECUTING.equals(phase)
                || GoalPhase.COMPLETION_CHECK.equals(phase)
                || GoalPhase.VERIFYING.equals(phase)
                || GoalPhase.RECOVERING.equals(phase);
    }

    /** 预算视图：轮次是唯一硬预算（恒 20），token/时长/工具调用只剩用量展示。 */
    private GoalBudgetVo budgetView(Goal goal) {
        return new GoalBudgetVo(
                GoalTexts.nz(goal.getUsedTokens()),
                GoalTexts.nz(goal.getUsedMs()),
                (int) GoalTexts.nz(goal.getUsedToolCalls()),
                GoalTexts.ni(goal.getTurnCounter()),
                GoalSettings.MAX_ROUNDS,
                Math.min(1.0, (double) GoalTexts.nz(goal.getTurnCounter()) / GoalSettings.MAX_ROUNDS));
    }

    private GoalOutcomeVo outcomeOf(Goal goal) {
        GoalOutcome o = GoalOutcome.fromJson(goal.getOutcomeJson());
        if (o == null) return null;
        return new GoalOutcomeVo(
                o.getState(),
                o.getCode(),
                o.getSummary(),
                o.getRemaining(),
                o.getVerifier(),
                GoalTexts.iso(o.getAt()),
                o.getEvidence() == null ? null : o.getEvidence().stream()
                        .map(e -> new GoalEvidenceItemVo(e.getKind(), e.getRef(), e.getNote(), e.getExitCode()))
                        .toList());
    }

    private int evidenceCount(String goalId) {
        try {
            Long n = evidenceMapper.selectCount(
                    com.baomidou.mybatisplus.core.toolkit.Wrappers.<GoalEvidence>lambdaQuery()
                            .eq(GoalEvidence::getGoalId, goalId)
                            .eq(GoalEvidence::getVerified, GoalEvidence.PASSED));
            return n == null ? 0 : n.intValue();
        } catch (Exception e) {
            return 0;
        }
    }

    /** 当前目标（恢复端点用）。 */
    public GoalPendingVo pending(String sessionId, Goal goal) {
        return new GoalPendingVo(goal == null ? null : view(goal));
    }

    /** 当前/最近一条目标（右栏与目标条回显，读 DB 不读框架）。 */
    public Goal latestGoal(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) return null;
        try {
            Goal goal = goalMapper.selectOne(new LambdaQueryWrapper<Goal>()
                    .eq(Goal::getSessionId, sessionId)
                    .orderByDesc(Goal::getCreatedAt)
                    .last("limit 1"));
            return GoalTexts.normalize(goal);
        } catch (Exception e) {
            log.warn("[GOAL] 最近目标查询失败: session={} {}", sessionId, e.getMessage());
            return null;
        }
    }
}
