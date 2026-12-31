package com.wenqu.ai.service.goal;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.engine.RunChannel;
import com.wenqu.ai.engine.RunEventType;
import com.wenqu.ai.mapper.GoalMapper;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.run.RunLiveEventPublisher;
import com.wenqu.ai.service.session.SessionEventService;
import com.wenqu.ai.service.chat.CollectingSseEmitter;
import com.wenqu.ai.service.chat.SessionLiveHub;
import lombok.extern.slf4j.Slf4j;

/**
 * 目标状态帧与共享运行时资源（从 {@link GoalService} 抽出）。
 *
 * <p>负责 deep_state / deep_turn 帧落账本与下发、租约释放、每目标一把锁与终态副作用适配。
 */
@Slf4j
final class GoalStateRuntime {

    private final GoalMapper goalMapper;
    private final GoalViewAssembler viewAssembler;
    private final SessionEventService sessionEventService;
    private final RunLiveEventPublisher chatRunBus;
    private final SessionLiveHub sessionLiveHub;

    /** 每目标一把锁：用户动作与轮次结算不许并发。跨实例由 DB 租约兜底。 */
    private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();

    /** 终态写入之后要做的两件事（发帧、放租约）：写口在 GoalTerminalWriter，动作留在本类。 */
    private final GoalTerminalWriter.SideEffects terminalFx = new GoalTerminalWriter.SideEffects() {
        @Override
        public void emitState(Goal goal, RunChannel channel) {
            GoalStateRuntime.this.emitState(goal, channel);
        }

        @Override
        public void releaseLease(Goal goal) {
            GoalStateRuntime.this.releaseLease(goal);
        }
    };

    GoalStateRuntime(GoalMapper goalMapper, GoalViewAssembler viewAssembler,
                     SessionEventService sessionEventService, RunLiveEventPublisher chatRunBus,
                     SessionLiveHub sessionLiveHub) {
        this.goalMapper = goalMapper;
        this.viewAssembler = viewAssembler;
        this.sessionEventService = sessionEventService;
        this.chatRunBus = chatRunBus;
        this.sessionLiveHub = sessionLiveHub;
    }

    GoalTerminalWriter.SideEffects terminalFx() {
        return terminalFx;
    }

    ReentrantLock lockFor(String id) {
        return locks.computeIfAbsent(id == null ? "" : id, k -> new ReentrantLock());
    }

    /** deep_state：账本（带 goal_id）+ 通道或总线。 */
    void emitState(Goal goal, RunChannel channel) {
        String frame = JSON.toJSONString(viewAssembler.view(goal));
        Long id = sessionEventService.appendForGoal(goal, goal.getLastTurnId(), "deep_state", frame);
        if (id != null) {
            goal.setLastEventId(id);
            try {
                // 只写游标列：整行 update 会把调度器刚抢到的 lease_owner/lease_until 覆盖成旧值。
                goalMapper.updateLastEventId(goal.getId(), id);
            } catch (Exception e) {
                log.warn("[GOAL] 记录事件游标失败 goal={}: {}", goal.getId(), e.getMessage());
            }
        }
        if (channel != null) {
            try {
                channel.emit(RunEventType.DEEP_STATE, frame);
            } catch (Exception e) {
                log.warn("[GOAL] 目标态帧下发失败（不影响状态）: goal={} {}", goal.getId(), e.getMessage());
            }
            if (channel.emitter() instanceof CollectingSseEmitter) {
                chatRunBus.publishMirrorToSession(goal.getSessionId(), "deep_state", frame);
            }
        } else {
            chatRunBus.publishMirrorToSession(goal.getSessionId(), "deep_state", frame);
        }
        pushLive(goal.getSessionId(), "goal_state", frame);
    }

    /** deep_turn：后台轮开跑（进账本不进镜像——它是帧不是状态）。 */
    void emitTurn(Goal goal, int n, String turnId, RunChannel channel) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("goalId", goal.getId());
        m.put("n", n);
        m.put("turnId", turnId);
        m.put("startedAt", System.currentTimeMillis());
        m.put("reason", "continuation");
        String frame = JSON.toJSONString(m);
        sessionEventService.appendForGoal(goal, turnId, "deep_turn", frame);
        if (channel != null) {
            try {
                channel.emit(RunEventType.DEEP_TURN, frame);
            } catch (Exception e) {
                log.warn("[GOAL] 目标轮帧下发失败（不影响执行）: goal={} {}", goal.getId(), e.getMessage());
            }
        } else {
            chatRunBus.publishToSession(goal.getSessionId(), "deep_turn", frame);
        }
        // 后台目标轮开跑：会话级长期订阅据此立即 /chat/resume 接流（取代前端 2.5s 探测）
        Map<String, Object> started = new LinkedHashMap<>();
        started.put("turnId", turnId == null ? "" : turnId);
        started.put("source", "goal");
        pushLive(goal.getSessionId(), "turn_started", JSON.toJSONString(started));
    }

    /** 推一条会话级稀疏事件到长期订阅（无订阅者时由 Hub 忽略）。 */
    private void pushLive(String sessionId, String type, String frame) {
        if (sessionLiveHub == null || sessionId == null || sessionId.isBlank()){ return; }
        try {
            sessionLiveHub.publish(sessionId, type, frame);
        } catch (Exception e) {
            log.warn("[GOAL] 会话推送失败 type={} session={}: {}", type, sessionId, e.getMessage());
        }
    }

    void releaseLease(Goal goal) {
        if (goal == null || goal.getLeaseOwner() == null){ return; }
        releaseLease(goal.getId(), goal.getLeaseOwner());
        goal.setLeaseOwner(null);
        goal.setLeaseUntil(null);
    }

    void releaseLease(String goalId, String owner) {
        try {
            goalMapper.releaseLease(goalId, owner);
        } catch (Exception e) {
            log.warn("[GOAL] 释放租约失败 goal={}: {}", goalId, e.getMessage());
        }
    }
}
