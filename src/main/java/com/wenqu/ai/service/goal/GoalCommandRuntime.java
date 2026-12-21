package com.wenqu.ai.service.goal;

import com.wenqu.ai.agent.goal.GoalContinuation;
import com.wenqu.ai.agent.goal.GoalPhase;
import com.wenqu.ai.agent.goal.GoalSettings;
import com.wenqu.ai.engine.RunChannel;
import com.wenqu.ai.mapper.GoalMapper;
import com.wenqu.ai.mapper.GoalRoundMapper;
import com.wenqu.ai.model.Goal;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.UUID;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.chat.MessageWrite;

/**
 * 目标用户动作（设为目标/停止/继续/改订/取消/删除，从 {@link GoalService} 抽出）。
 */
@Slf4j
final class GoalCommandRuntime {

    private final GoalMapper goalMapper;
    private final GoalRoundMapper roundMapper;
    private final SessionService sessionService;
    private final GoalAbortGuard abortGuard;
    private final GoalTerminalWriter terminalWriter;
    private final GoalSettings settings;
    private final GoalStateRuntime state;
    private final GoalQueryRuntime query;

    GoalCommandRuntime(GoalMapper goalMapper, GoalRoundMapper roundMapper,
                       SessionService sessionService, GoalAbortGuard abortGuard,
                       GoalTerminalWriter terminalWriter, GoalSettings settings,
                       GoalStateRuntime state, GoalQueryRuntime query) {
        this.goalMapper = goalMapper;
        this.roundMapper = roundMapper;
        this.sessionService = sessionService;
        this.abortGuard = abortGuard;
        this.terminalWriter = terminalWriter;
        this.settings = settings;
        this.state = state;
        this.query = query;
    }

    /**
     * 设为目标：建行即入队，调度器在一个节拍内起首轮。
     * <p>同会话已有未结束目标时不允许再建：要么改它、要么先删/等它做完。
     */
    public Goal start(String sessionId, String uid, String agentId, String objective, RunChannel channel) {
        String text = GoalTexts.normalizeObjective(objective);
        synchronized (state.lockFor("session:" + sessionId)) {
            Goal current = query.currentGoal(sessionId);
            if (current != null) {
                throw new IllegalStateException("这条会话已有目标，先改它、继续它或删除它");
            }
            LocalDateTime now = LocalDateTime.now();
            Goal goal = new Goal();
            goal.setId(UUID.randomUUID().toString().replace("-", ""));
            goal.setSessionId(sessionId);
            goal.setUserId(uid);
            goal.setAgentId(agentId);
            // 作答方钉到会话上：目标轮按「目标行 → 会话列 → 平台默认」解析，会话列空着就会
            // 掉回平台默认档（用户轮 auto、目标轮逐次确认）。只在未绑定时写，不覆盖用户已选。
            if (agentId != null && !agentId.isBlank()){ sessionService.pinAgentIfAbsent(sessionId, agentId); }
            goal.setObjective(text);
            goal.setStatus(GoalService.RUNNING);
            goal.setPhase(GoalPhase.QUEUED);
            goal.setObjectiveVersion(0);
            goal.setTurnCounter(0);
            goal.setUsedTurns(0);
            goal.setUsedTokens(0L);
            goal.setUsedToolCalls(0);
            goal.setUsedMs(0L);
            goal.setAttempt(0);
            goal.setNoProgressRounds(0);
            goal.setRecoveryCount(0);
            goal.setRowVersion(0L);
            goal.setNextRunAt(now);
            goal.setCreatedAt(now);
            goal.setStartedAt(now);
            GoalContinuation c = GoalContinuation.of(text);
            c.setObjectiveVersion(0);
            goal.setContinuationJson(c.toJson());
            // 新会话直接 /deep：会话行由本方法兜底建在「发起人」名下。交给后台目标轮去建的话，
            // 那里没有请求身份，占位会话会落到 system，用户打开自己刚起的执行会「无权访问」。
            sessionService.ensureOwnedOrCreate(sessionId, uid);
            goalMapper.insert(goal);
            // 对话里留一行回声：换过目标之后，光靠 c_ai_goal 一行读不出「什么时候定了什么目标」
            echoGoalCommand(sessionId, goal.getId(), text);
            log.info("[GOAL] 目标已入队: goal={} session={} 轮数上限={}",
                    goal.getId(), sessionId, GoalSettings.MAX_ROUNDS);
            state.emitState(goal, channel);
            return goal;
        }
    }

    /** 目标指令回声：把这句「设为目标」按普通用户消息落进对话，再补一列标记。 */
    private void echoGoalCommand(String sessionId, String goalId, String objective) {
        try {
            String messageId = sessionService.appendMessage(MessageWrite.builder()
                    .sessionId(sessionId)
                    .role("user")
                    .content(objective)
                    .build());
            sessionService.markGoalCommand(messageId, goalId);
        } catch (Exception e) {
            log.warn("[GOAL] 目标指令回声落库失败（不影响目标）: goal={} {}", goalId, e.getMessage());
        }
    }

    /** 停止（DSH: pause）：停下自动续跑，状态与进度都留着；正在跑的目标轮会被打断。 */
    @Transactional(rollbackFor = Exception.class)
    public Goal pause(String goalId, String uid, RunChannel channel) {
        Goal goal = query.own(goalId, uid);
        synchronized (state.lockFor(goalId)) {
            goal = query.reload(goalId);
            if (GoalService.PAUSED.equals(goal.getStatus())){ return goal; }
            if (!GoalService.ACTIVE.contains(goal.getStatus())) {
                throw new IllegalStateException("只有进行中的目标可以停止");
            }
            if (roundMapper.runningOf(goalId) != null) {
                markRunningRoundAborted(goal);
                interruptRunningGoalTurn(goal);
            }
            goal.setStatus(GoalService.PAUSED);
            goal.setPhase(GoalPhase.QUEUED);
            goal.setEndReason("stopped");
            goal.setBlockedReason(null);
            goal.setWaitingReason(null);
            goal.setNextRunAt(null);
            goalMapper.updateById(goal);
            state.releaseLease(goal);
            state.emitState(goal, channel);
            log.info("[GOAL] 目标已停止: goal={}", goalId);
            return goal;
        }
    }

    /** 继续（DSH: resume）：从停下那一轮之后接着跑；受阻原因/结果一并清掉。 */
    @Transactional(rollbackFor = Exception.class)
    public Goal resume(String goalId, String uid, RunChannel channel) {
        Goal goal = query.own(goalId, uid);
        synchronized (state.lockFor(goalId)) {
            goal = query.reload(goalId);
            if (GoalService.RUNNING.equals(goal.getStatus()) || GoalService.QUEUED.equals(goal.getStatus())) {
                // 幂等「继续」：进程重启后 UI 可能显示「待恢复」但状态仍是 RUNNING。没有在飞的轮时，
                // 把下一轮时间拨到现在并放掉可能残留的旧租约，让调度器重新接手；有轮在飞则不动。
                if (roundMapper.runningOf(goalId) == null) {
                    // 只在「确实没人跟」时放租约：进程重启/心跳停了才放；租约还新鲜时别把
                    // 正在装配实例的 worker 踢掉（那会让它抢跟随位失败、白等 30 秒）。
                    if (query.isStale(goal)){ state.releaseLease(goal); }
                    goal.setNextRunAt(LocalDateTime.now());
                    goalMapper.updateById(goal);
                    state.emitState(goal, channel);
                }
                return goal;
            }
            if (!GoalService.PAUSED.equals(goal.getStatus()) && !GoalService.FAILED.equals(goal.getStatus())) {
                throw new IllegalStateException("这条目标不在暂停状态");
            }
            goal.setStatus(GoalService.RUNNING);
            goal.setPhase(GoalPhase.QUEUED);
            goal.setEndReason(null);
            goal.setBlockedReason(null);
            goal.setOutcomeJson(null);
            goal.setErrorClass(null);
            goal.setWaitingReason(null);
            goal.setAttempt(0);
            goal.setNextRunAt(LocalDateTime.now());
            goalMapper.updateById(goal);
            state.emitState(goal, channel);
            log.info("[GOAL] 目标继续: goal={} 已跑 {} 轮", goalId, goal.getTurnCounter());
            return goal;
        }
    }

    /** 改目标原文（DSH: edit）：版本递增；正在跑的下一轮用新原文，在飞那一轮不受影响。 */
    @Transactional(rollbackFor = Exception.class)
    public Goal edit(String goalId, String uid, String objective, RunChannel channel) {
        Goal goal = query.own(goalId, uid);
        String text = GoalTexts.normalizeObjective(objective);
        synchronized (state.lockFor(goalId)) {
            goal = query.reload(goalId);
            // 未完成（FAILED）也允许直接改：用户最常见的动作就是「改一下再试」，
            // 先逼他点一次继续再看原文，等于把一件事拆成两步。保存后自动继续。
            if (!GoalService.CURRENT.contains(goal.getStatus()) && !GoalService.FAILED.equals(goal.getStatus())) {
                throw new IllegalStateException("这条目标已经结束了，改不了");
            }
            boolean revive = GoalService.FAILED.equals(goal.getStatus());
            goal.setObjective(text);
            goal.setObjectiveVersion(goal.getObjectiveVersion() == null ? 1 : goal.getObjectiveVersion() + 1);
            GoalContinuation c = query.continuation(goal);
            c.setObjective(text);
            c.setObjectiveVersion(goal.getObjectiveVersion());
            c.setForceReplan(true);
            c.setCompletionCheck(false);
            c.setCompletionCheckCount(0);
            goal.setContinuationJson(c.toJson());
            // 不在请求线程里起轮：只把下一轮时间拨到「现在」，调度器一个节拍内接手。
            if (revive) {
                // 未完成的目标改完直接复活：清掉失败原因与旧结果，状态回到排队，
                // 下一拍按新原文重跑（与 resume 同一套字段清理）。
                goal.setStatus(GoalService.RUNNING);
                goal.setPhase(GoalPhase.QUEUED);
                goal.setEndReason(null);
                goal.setBlockedReason(null);
                goal.setWaitingReason(null);
                goal.setOutcomeJson(null);
                goal.setErrorClass(null);
                goal.setAttempt(0);
            }
            if (GoalService.ACTIVE.contains(goal.getStatus())) {
                goal.setNextRunAt(LocalDateTime.now());
            }
            goalMapper.updateById(goal);
            state.emitState(goal, channel);
            log.info("[GOAL] 目标已改订: goal={} v={}", goalId, goal.getObjectiveVersion());
            return goal;
        }
    }

    /** 取消（DSH: cancel）：结束这次推进并留痕——目标条收起，终态卡留在消息流里。 */
    @Transactional(rollbackFor = Exception.class)
    public Goal cancel(String goalId, String uid, RunChannel channel) {
        Goal goal = query.own(goalId, uid);
        synchronized (state.lockFor(goalId)) {
            goal = query.reload(goalId);
            // 已完成/已取消没有「取消」可说；但 FAILED（未完成）仍算用户管着的活目标，
            // 条子上给着「取消目标」就必须真的能取消——不能悄悄收到一条空操作。
            if (!GoalService.FAILED.equals(goal.getStatus())
                    && GoalService.TERMINAL.contains(goal.getStatus())) {
                return goal;
            }
            interruptRunningRound(goal);
            finish(goal, GoalService.CANCELLED, "cancelled", channel);
            log.info("[GOAL] 目标已取消: goal={} 已跑 {} 轮", goalId, GoalTexts.nz(goal.getTurnCounter()));
            return goal;
        }
    }

    /** 删除记录（DSH: delete）：只有终态可删；界面/回显一并消失，历史与已跑出来的内容仍留在会话里。 */
    @Transactional(rollbackFor = Exception.class)
    public Goal deleteRecord(String goalId, String uid, RunChannel channel) {
        Goal goal = query.own(goalId, uid);
        synchronized (state.lockFor(goalId)) {
            goal = query.reload(goalId);
            if (!GoalService.TERMINAL.contains(goal.getStatus())) {
                throw new IllegalStateException("目标还在推进：请先取消目标，再删除记录");
            }
            interruptRunningRound(goal);
            finish(goal, GoalService.CANCELLED, "cleared", channel);
            log.info("[GOAL] 目标记录已删除: goal={}", goalId);
            return goal;
        }
    }

    private void interruptRunningGoalTurn(Goal goal) {
        abortGuard.interruptRunningGoalTurn(goal);
    }

    private void interruptRunningRound(Goal goal) {
        abortGuard.interruptRunningRound(goal);
    }

    private void markRunningRoundAborted(Goal goal) {
        abortGuard.markRunningRoundAborted(goal);
    }

    /** 这一轮真的收场了，摘掉叫停标记。 */
    public void clearTurnAbort(String turnId) {
        abortGuard.clearTurnAbort(turnId);
    }

    /** 这一轮目标轮是不是已经被叫停（应当尽快退出、不再产生任何交付）。 */
    public boolean goalTurnAborted(String turnId) {
        return abortGuard.goalTurnAborted(turnId);
    }

    /** 用户取消/删除：落终态、写 Outcome、释放租约。 */
    private void finish(Goal goal, String status, String endReason, RunChannel channel) {
        terminalWriter.finish(goal, status, endReason, channel, state.terminalFx());
    }
}
