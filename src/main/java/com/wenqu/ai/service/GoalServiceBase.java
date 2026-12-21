package com.wenqu.ai.service;

import com.wenqu.ai.engine.RunChannel;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.vo.goal.GoalEventVo;
import com.wenqu.ai.vo.goal.GoalPendingVo;
import com.wenqu.ai.vo.goal.GoalVo;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 目标模式对外服务的方法门面（从 {@link GoalService} 抽出，保留原 public 签名）。
 */
public abstract class GoalServiceBase {

    private final GoalStateRuntime state;
    private final GoalQueryRuntime query;
    private final GoalCommandRuntime commands;
    private final GoalToolRuntime tools;
    private final GoalLeaseRuntime lease;
    private final GoalLaunchRuntime launch;
    private final GoalRoundLifecycle lifecycle;

    GoalServiceBase(GoalCore core) {
        this.state = core.state();
        this.query = core.query();
        this.commands = core.commands();
        this.tools = core.tools();
        this.lease = core.lease();
        this.launch = core.launch();
        this.lifecycle = core.lifecycle();
    }

    /** 续跑驱动（引擎侧实现）。由装配处显式绑定——引擎是那里 new 的，不归 Spring 管。 */
    public void bindTurnDriver(GoalService.GoalTurnDriver driver) {
        launch.bindTurnDriver(driver);
    }

    /** 绑定会话轮级互斥（引擎侧 ChatRunRuntime 的同一把锁）。 */
    public void bindSessionGate(GoalService.SessionGate gate) {
        launch.bindSessionGate(gate);
    }

    /** 已释放的会话轮锁：正常路径由跟随循环收尾释放，起轮阶段的早退分支也走这里。 */
    public void releaseSession(String sessionId) {
        launch.releaseSession(sessionId);
    }

    /** 用户轮开始前的让位：在飞的目标轮停掉并转暂停（用户优先）。 */
    public boolean preemptForUserTurn(String sessionId, String userId) {
        return lifecycle.noteUserTurn(sessionId, userId, null);
    }

    /** 这个智能体开不开目标模式（资源级三态：null=开）。 */
    public boolean enabledFor(Agent agent) {
        return agent == null || agent.getGoalEnabled() == null || agent.getGoalEnabled() == 1;
    }

    /** 设为目标：建行即入队，调度器在一个节拍内起首轮。 */
    public Goal start(String sessionId, String uid, String agentId, String objective, RunChannel channel) {
        return commands.start(sessionId, uid, agentId, objective, channel);
    }

    /** 停止（DSH: pause）：停下自动续跑，状态与进度都留着；正在跑的目标轮会被打断。 */
    @Transactional(rollbackFor = Exception.class)
    public Goal pause(String goalId, String uid, RunChannel channel) {
        return commands.pause(goalId, uid, channel);
    }

    /** 继续（DSH: resume）：从停下那一轮之后接着跑；受阻原因/结果一并清掉。 */
    @Transactional(rollbackFor = Exception.class)
    public Goal resume(String goalId, String uid, RunChannel channel) {
        return commands.resume(goalId, uid, channel);
    }

    /** 改目标原文（DSH: edit）：版本递增；正在跑的下一轮用新原文，在飞那一轮不受影响。 */
    @Transactional(rollbackFor = Exception.class)
    public Goal edit(String goalId, String uid, String objective, RunChannel channel) {
        return commands.edit(goalId, uid, objective, channel);
    }

    /** 取消（DSH: cancel）：结束这次推进并留痕。 */
    @Transactional(rollbackFor = Exception.class)
    public Goal cancel(String goalId, String uid, RunChannel channel) {
        return commands.cancel(goalId, uid, channel);
    }

    /** 删除记录（DSH: delete）：只有终态可删。 */
    @Transactional(rollbackFor = Exception.class)
    public Goal deleteRecord(String goalId, String uid, RunChannel channel) {
        return commands.deleteRecord(goalId, uid, channel);
    }

    /** 这一轮真的收场了，摘掉叫停标记。 */
    public void clearTurnAbort(String turnId) {
        commands.clearTurnAbort(turnId);
    }

    /** 这一轮目标轮是不是已经被叫停。 */
    public boolean goalTurnAborted(String turnId) {
        return commands.goalTurnAborted(turnId);
    }

    /** 抢一批可调度的目标（条件 UPDATE，affected=1 才算抢到）。 */
    public List<Goal> claimReady(String owner, int limit) {
        return lease.claimReady(owner, limit);
    }

    /** 续租：调度器每跳续一次，进程卡住时租约自然过期。 */
    public void renewLeases(String owner) {
        lease.renewLeases(owner);
    }

    /** 回收过期租约。 */
    public void recoverExpiredLeases(String owner) {
        lease.recoverExpiredLeases(owner);
    }

    /** 调度器抢到租约后真正起一轮（在 worker 线程里跑）。 */
    public void runClaimed(Goal claimed, String owner) {
        launch.runClaimed(claimed, owner);
    }

    /** 引擎在跟随位重试支路上重抢会话锁。 */
    public boolean acquireSessionForTurn(String sessionId) {
        return launch.acquireSessionForTurn(sessionId);
    }

    /** 一轮收尾（引擎在跟随循环里调）。 */
    public void onRoundSettled(String sessionId, String userId, String turnId, long machineMs,
                               int toolCalls, RunChannel channel, String answer, boolean healthy,
                               boolean stopped, String failure) {
        lifecycle.onRoundSettled(sessionId, userId, turnId, machineMs, toolCalls, channel,
                answer, healthy, stopped, failure);
    }

    /** 用户自己那一轮开跑时调用：后台目标轮还在飞就让位（用户优先），目标转暂停。 */
    public boolean noteUserTurn(String sessionId, String uid, RunChannel channel) {
        return lifecycle.noteUserTurn(sessionId, uid, channel);
    }

    /** 用户那一轮收尾后接上目标（不再直接起轮，只把下一轮时间拨到现在，由调度器接手）。 */
    public void onUserTurnEnd(String sessionId, String uid, String endedTurnId) {
        lifecycle.onUserTurnEnd(sessionId, uid, endedTurnId);
    }

    /** 后台轮被用户打断/自行失败：目标转 PAUSED（不是终态——回来可续）。 */
    public void markContinueFailed(Goal goal, String reason) {
        launch.markContinueFailed(goal, reason);
    }

    /** 这个轮号是不是「完成检查轮」（引擎据此收窄工具面）。 */
    public boolean isCompletionCheck(String turnId) {
        return tools.isCompletionCheck(turnId);
    }

    /** 目标轮是否还能提交（提交前复查：目标可能刚被用户删掉/停掉）。 */
    public boolean runnable(Goal goal) {
        return tools.runnable(goal);
    }

    public String recordProposal(GoalService.Proposal proposal) {
        return tools.recordProposal(proposal);
    }

    public String recordProposal(String turnId, String summary, String evidenceJson,
                                 String remainingJson, Boolean blocked, String blockedReason) {
        return tools.recordProposal(turnId, summary, evidenceJson, remainingJson, blocked, blockedReason);
    }

    public String recordNote(GoalService.NoteRecord note) {
        return tools.recordNote(note);
    }

    public String recordNote(String turnId, String planJson, String factsJson, String artifactsJson,
                             String stage, String summary, String remainingJson) {
        return tools.recordNote(turnId, planJson, factsJson, artifactsJson, stage, summary, remainingJson);
    }

    /** 用户交互轮拼进模型输入的一句目标上下文；没有当前目标时返回空串。 */
    public String contextNoteFor(String sessionId) {
        return query.contextNoteFor(sessionId);
    }

    public Goal currentGoal(String sessionId) {
        return query.currentGoal(sessionId);
    }

    /** 当前/最近一条目标（右栏与目标条回显，读 DB 不读框架） */
    public Goal latestGoal(String sessionId) {
        return query.latestGoal(sessionId);
    }

    public Goal get(String goalId) {
        return query.get(goalId);
    }

    /** 当前目标（恢复端点用）。 */
    public GoalPendingVo pending(String sessionId, String uid) {
        return query.pending(sessionId, uid);
    }

    /** 目标过程账本（按 goal_id 聚合；过程面板深链/断线增量用）。 */
    public List<GoalEventVo> goalEvents(String sessionId, String userId, String goalId) {
        return query.goalEvents(sessionId, userId, goalId);
    }

    public List<GoalEventVo> goalEvents(String sessionId, String userId, String goalId, long afterId) {
        return query.goalEvents(sessionId, userId, goalId, afterId);
    }

    /** 前端视图模型（右栏、目标条、deep_state 帧共用同一份）。 */
    public GoalVo view(Goal goal) {
        return query.view(goal);
    }

    /** 是否「待恢复」。 */
    boolean isStale(Goal goal) {
        return query.isStale(goal);
    }

    /** deep_state：账本（带 goal_id）+ 通道或总线。 */
    public void emitState(Goal goal, RunChannel channel) {
        state.emitState(goal, channel);
    }

    /** deep_turn：后台轮开跑（进账本不进镜像——它是帧不是状态）。 */
    public void emitTurn(Goal goal, int n, String turnId, RunChannel channel) {
        state.emitTurn(goal, n, turnId, channel);
    }
}
