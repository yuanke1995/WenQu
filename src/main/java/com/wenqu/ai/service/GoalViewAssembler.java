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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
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
    public Map<String, Object> view(Goal goal) {
        Map<String, Object> m = new LinkedHashMap<>();
        GoalContinuation c = GoalTexts.continuationOf(goal);
        m.put("goalId", goal.getId());
        m.put("status", goal.getStatus());
        m.put("phase", goal.getPhase());
        m.put("stage", c == null ? null : c.getStage());
        m.put("objective", goal.getObjective());
        m.put("objectiveVersion", goal.getObjectiveVersion());
        m.put("round", GoalTexts.nz(goal.getTurnCounter()));
        m.put("maxRounds", GoalSettings.MAX_ROUNDS);
        m.put("hint", hintOf(goal));
        m.put("endReason", goal.getEndReason());
        m.put("blockedReason", goal.getBlockedReason());
        m.put("waitingReason", goal.getWaitingReason());
        m.put("errorClass", goal.getErrorClass());
        m.put("attempt", GoalTexts.nz(goal.getAttempt()));
        m.put("noProgressRounds", GoalTexts.nz(goal.getNoProgressRounds()));
        m.put("live", isLive(goal));
        m.put("stale", isStale(goal));
        m.put("firstTurnId", goal.getFirstTurnId() == null ? "" : goal.getFirstTurnId());
        m.put("lastTurnId", goal.getLastTurnId() == null ? "" : goal.getLastTurnId());
        m.put("lastEventId", goal.getLastEventId());
        m.put("nextRunAt", GoalTexts.iso(goal.getNextRunAt()));
        m.put("budget", budgetView(goal));
        m.put("outcome", outcomeOf(goal));
        m.put("evidenceCount", evidenceCount(goal.getId()));
        m.put("createdAt", GoalTexts.iso(goal.getCreatedAt()));
        m.put("startedAt", GoalTexts.iso(goal.getStartedAt()));
        m.put("endedAt", GoalTexts.iso(goal.getEndedAt()));
        return m;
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
    private Map<String, Object> budgetView(Goal goal) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("tokens", GoalTexts.nz(goal.getUsedTokens()));
        b.put("ms", GoalTexts.nz(goal.getUsedMs()));
        b.put("toolCalls", (int) GoalTexts.nz(goal.getUsedToolCalls()));
        b.put("rounds", GoalTexts.ni(goal.getTurnCounter()));
        b.put("maxRounds", GoalSettings.MAX_ROUNDS);
        b.put("percent", Math.min(1.0,
                (double) GoalTexts.nz(goal.getTurnCounter()) / GoalSettings.MAX_ROUNDS));
        return b;
    }

    private Map<String, Object> outcomeOf(Goal goal) {
        GoalOutcome o = GoalOutcome.fromJson(goal.getOutcomeJson());
        if (o == null) return null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("state", o.getState());
        m.put("code", o.getCode());
        m.put("summary", o.getSummary());
        m.put("remaining", o.getRemaining());
        m.put("verifier", o.getVerifier());
        m.put("at", GoalTexts.iso(o.getAt()));
        m.put("evidence", o.getEvidence());
        return m;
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

    /** 当前目标（恢复端点用）：形状 {@code {goal: 视图|null}}。 */
    public Map<String, Object> pending(String sessionId, Goal goal) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("goal", goal == null ? null : view(goal));
        return out;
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
