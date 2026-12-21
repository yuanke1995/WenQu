package com.wenqu.ai.service.goal;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.agent.goal.GoalContinuation;
import com.wenqu.ai.agent.goal.GoalErrorClass;
import com.wenqu.ai.agent.goal.GoalOutcome;
import com.wenqu.ai.agent.goal.GoalPhase;
import com.wenqu.ai.agent.goal.GoalPromptBuilder;
import com.wenqu.ai.agent.goal.GoalProposal;
import com.wenqu.ai.agent.goal.GoalSettings;
import com.wenqu.ai.agent.goal.GoalVerdict;
import com.wenqu.ai.agent.goal.GoalVerifier;
import com.wenqu.ai.engine.RunChannel;
import com.wenqu.ai.engine.RunEventType;
import com.wenqu.ai.mapper.GoalMapper;
import com.wenqu.ai.mapper.GoalRoundMapper;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.model.GoalRound;
import com.wenqu.ai.model.SessionEvent;
import com.wenqu.ai.service.agents.ArtifactService;
import com.wenqu.ai.service.chat.ChatRunBus;
import com.wenqu.ai.service.chat.CollectingSseEmitter;
import com.wenqu.ai.service.chat.MessageWrite;
import com.wenqu.ai.service.session.SessionEventService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.vo.goal.GoalEventVo;
import com.wenqu.ai.vo.goal.GoalPendingVo;
import com.wenqu.ai.vo.goal.GoalVo;
import lombok.extern.slf4j.Slf4j;

/**
 * 目标模式的任务运行时（问渠这一侧的全部「目标」控制面）。
 *
 * <p>职责分工：
 * <ul>
 *   <li><b>调度分离</b>：状态迁移不再由「轮终回调直接起下一轮」驱动。{@link #claimReady} 由
 *       {@code GoalScheduler} 周期调用，用 DB 租约条件更新抢到唯一执行权；引擎只负责跑一轮，
 *       跑完调 {@link #onRoundSettled} 写结果。</li>
 *   <li><b>权威状态</b>：{@link GoalContinuation} 保存目标/阶段/计划/事实/产物/失败尝试/缺口，
 *       每轮提示词由 {@link GoalPromptBuilder} 从它生成，不再靠聊天历史猜进度。</li>
 *   <li><b>证据完成</b>：模型通过 {@code goal_submit} 只提交申请；{@link GoalVerifier} 逐条核验
 *       证据后才允许 {@link #ACHIEVED}。文本 marker 只作为「申请」的兼容入口，不再直接算完成。</li>
 *   <li><b>预算/进展/恢复</b>：Token/时长/工具调用/轮次硬预算；连续无进展转暂停；
 *       租约过期由 {@link #recoverExpiredLeases} 对账后恢复或转暂停。</li>
 * </ul>
 *
 * <p>对外阶段仍是四档（RUNNING/PAUSED/ACHIEVED/CANCELLED）加 FAILED 与等待态；内部阶段见
 * {@link GoalPhase}。同会话至多一条未结束目标。
 *
 * @author yuanke
 */
@Service
@Slf4j
public class GoalService {
    // ==================== 对外阶段 ====================

    /** 已入队/正在自动推进（UI 都读作「进行中」） */
    public static final String QUEUED = "QUEUED";
    public static final String RUNNING = "RUNNING";
    /** 停下可继续（用户停止/受阻/无进展/异常） */
    public static final String PAUSED = "PAUSED";
    /** 证据核验通过 */
    public static final String ACHIEVED = "ACHIEVED";
    /** 预算耗尽/不可恢复失败（可继续，但预算不重置） */
    public static final String FAILED = "FAILED";
    /** 用户删除 */
    public static final String CANCELLED = "CANCELLED";
    /** 等待人工审批（内部阶段，状态仍归 RUNNING） */
    public static final String WAITING_APPROVAL = "WAITING_APPROVAL";
    /** 等待外部事件/异步工具 */
    public static final String WAITING_EVENT = "WAITING_EVENT";
    /** 正在核验完成申请 */
    public static final String VERIFYING = "VERIFYING";

    /** 同会话「还归用户管」的目标：有这些状态的行才算当前目标。 */
    static final Set<String> CURRENT = Set.of(QUEUED, RUNNING, PAUSED, VERIFYING,
            WAITING_APPROVAL, WAITING_EVENT);
    /** 会被调度器继续推进的状态。 */
    static final Set<String> ACTIVE = Set.of(QUEUED, RUNNING, VERIFYING,
            WAITING_APPROVAL, WAITING_EVENT);
    static final Set<String> TERMINAL = Set.of(ACHIEVED, FAILED, CANCELLED);

    /**
     * 目标轮的轮 id 前缀（跨轮续跑的幂等键 {@code goal:{goalId}:{n}}）。
     * <p>站内通知按它认「这一轮属不属于某个目标」：目标轮不逐轮报「跑完了」，只由目标自己说话一次，
     * 否则一个长目标会把铃铛变成进度条。续跑发起口（框架引擎）与本类的跨轮入口都拼这一个前缀，
     * 不许各写一份字面量。
     */
    public static final String GOAL_TURN_ID_PREFIX = "goal:";

    /** 目标原文产品上限（与 c_ai_goal.objective 列宽对齐，不是运营旋钮）。 */
    public static final int MAX_OBJECTIVE_CHARS = 4000;

    // 与 schema.sql 列宽对齐的截断上限：是存储契约，不做配置。
    private static final int MAX_SUMMARY_CHARS = 2000;
    private static final int MAX_BLOCKED_CHARS = 1000;
    private static final int MAX_PROPOSAL_SUMMARY_CHARS = 4000;
    private static final int MAX_FAILURE_CHARS = 500;
    private static final int MAX_FACT_ITEM_CHARS = 200;

    private final GoalMapper goalMapper;
    private final GoalRoundMapper roundMapper;
    private final SessionEventService sessionEventService;
    private final ChatRunBus chatRunBus;
    private final SessionService sessionService;
    private final ArtifactService artifactService;
    private final GoalSettings settings;
    private final GoalPromptBuilder promptBuilder;
    /** 只读视图模型（右栏/目标条/deep_state 帧同一份口径） */
    private final GoalViewAssembler viewAssembler;
    /** 终态/暂停写入（status/phase/end_reason/outcome 一组列的唯一写口） */
    private final GoalTerminalWriter terminalWriter;
    /** 叫停判定与中断（内存标记 + 库内第一手事实两条判据） */
    private final GoalAbortGuard abortGuard;
    /** 目标轮收尾的七档状态迁移（原 onRoundSettled 280 行） */
    private final GoalRoundSettler settler;
    /** 租约抢占/续租/崩溃恢复 */
    private final GoalLeaseReclaimer reclaimer;
    /** 目标轮起跑（抢锁—建行—提交—失败回收） */
    private final GoalRoundLauncher launcher;

    /** 终态写入之后要做的两件事（发帧、放租约）：写口在 GoalTerminalWriter，动作留在本类。 */
    private final GoalTerminalWriter.SideEffects terminalFx = new GoalTerminalWriter.SideEffects() {
        @Override
        public void emitState(Goal goal, RunChannel channel) {
            GoalService.this.emitState(goal, channel);
        }

        @Override
        public void releaseLease(Goal goal) {
            GoalService.this.releaseLease(goal);
        }
    };
    /** 目标进终态时喊人回来（旁路：写不进通知不影响目标本身）。跨轮不逐轮报，只在这一处说话 */
    /** 插话待发队列：目标取消/删除后，还排着的项不能再假装「等轮开跑」 */

    /** 续跑驱动（引擎实现，构造期后绑）：控制流归调度器，这里只把一轮交给引擎。 */
    private volatile GoalTurnDriver turnDriver;

    /**
     * 会话轮级互斥（引擎侧实现，构造期后绑）：目标轮与用户轮共用同一把锁。
     * <p>为什么目标轮也要过这把锁：仓库里原本有两把——用户轮拿 {@code tryBeginTurn}，
     * 目标轮只拿跟随位，于是「用户插话」与「目标续跑」真的能同时跑（线上 17:42–17:45 两轮并行、
     * 同一张审批卡发两次、同一 turn 落两条回答）。DSH 的口径是「自动轮只在整个 agent 空闲时起跑」，
     * 这里用同一把会话锁兑现它：抢不到就让位重试，绝不并行。
     */
    public interface SessionGate {
        boolean acquire(String sessionId);

        void release(String sessionId);
    }

    private volatile SessionGate sessionGate;
    /**
     * 本进程里「目标轮握着哪几个会话的轮锁」。
     * <p>只做两件事：让释放幂等（起轮异常与跟随收尾可能各兜一次），以及保证绝不去释放
     * <b>别人（用户轮）</b>刚抢到的锁——晚到的重复释放会把用户的轮锁删掉，那比泄漏更难查。
     */
    private final java.util.Set<String> gateHeld = ConcurrentHashMap.newKeySet();
    /** 目标轮让位重试间隔：用户轮通常一轮几十秒，按节拍重抢比死等简单，也不会占着租约空转。 */
    private static final long GATE_RETRY_SECONDS = 2L;

    /** 每目标一把锁：用户动作与轮次结算不许并发。跨实例由 DB 租约兜底。 */
    private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();

    public GoalService(GoalMapper goalMapper, GoalRoundMapper roundMapper,
                       SessionEventService sessionEventService, ChatRunBus chatRunBus,
                       SessionService sessionService, ArtifactService artifactService,
                       GoalSettings settings, GoalPromptBuilder promptBuilder,
                       GoalViewAssembler viewAssembler,
                       GoalTerminalWriter terminalWriter, GoalAbortGuard abortGuard,
                       GoalRoundSettler settler, GoalLeaseReclaimer reclaimer,
                       GoalRoundLauncher launcher) {
        this.goalMapper = goalMapper;
        this.roundMapper = roundMapper;
        this.sessionEventService = sessionEventService;
        this.chatRunBus = chatRunBus;
        this.sessionService = sessionService;
        this.artifactService = artifactService;
        this.settings = settings;
        this.promptBuilder = promptBuilder;
        this.viewAssembler = viewAssembler;
        this.terminalWriter = terminalWriter;
        this.abortGuard = abortGuard;
        this.settler = settler;
        this.reclaimer = reclaimer;
        this.launcher = launcher;
    }

    /** 续跑驱动（引擎侧实现）。由装配处显式绑定——引擎是那里 new 的，不归 Spring 管。 */
    public void bindTurnDriver(GoalTurnDriver driver) {
        this.turnDriver = driver;
    }

    /** 绑定会话轮级互斥（引擎侧 ChatRunRuntime 的同一把锁）。 */
    public void bindSessionGate(SessionGate gate) {
        this.sessionGate = gate;
    }

    /** 已释放的会话轮锁：正常路径由跟随循环收尾释放，起轮阶段的早退分支也走这里。 */
    public void releaseSession(String sessionId) {
        SessionGate gate = this.sessionGate;
        if (gate == null || sessionId == null || sessionId.isBlank()){ return; }
        if (!gateHeld.remove(sessionId)){ return; }// 幂等：本进程没握着这把锁就不动它// 幂等：本进程没握着这把锁就不动它
        try {
            gate.release(sessionId);
        } catch (RuntimeException e) {
            log.warn("[GOAL] 释放会话轮锁失败 session={}: {}", sessionId, e.toString());
        }
    }

    /**
     * 用户轮开始前的让位：在飞的目标轮停掉并转暂停（用户优先）。
     * <p>幂等：没有在飞的目标轮、目标不在进行中、或轮次行还没建出来时都是安全的空操作。
     * <p>返回后调用方需要等会话锁释放（目标轮是协作式中断，不见得当场退出）。
     */
    public boolean preemptForUserTurn(String sessionId, String userId) {
        return noteUserTurn(sessionId, userId, null);
    }

    /** 跨轮续跑的发起口（实现里做 submit + 跟随，见 AgentscopeChatEngine#submitGoalTurn）。 */
    public interface GoalTurnDriver {
        void continueTurn(Goal goal, String input, int n);
    }

    /** 这个智能体开不开目标模式（资源级三态：null=开）。 */
    public boolean enabledFor(com.wenqu.ai.model.Agent agent) {
        return agent == null || agent.getGoalEnabled() == null || agent.getGoalEnabled() == 1;
    }

    // ==================== 用户动作 ====================

    /**
     * 设为目标：建行即入队，调度器在一个节拍内起首轮。
     * <p>同会话已有未结束目标时不允许再建：要么改它、要么先删/等它做完。
     */
    public Goal start(String sessionId, String uid, String agentId, String objective, RunChannel channel) {
        String text = GoalTexts.normalizeObjective(objective);
        synchronized (lockFor("session:" + sessionId)) {
            Goal current = currentGoal(sessionId);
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
            goal.setStatus(RUNNING);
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
            emitState(goal, channel);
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
        Goal goal = own(goalId, uid);
        synchronized (lockFor(goalId)) {
            goal = reload(goalId);
            if (PAUSED.equals(goal.getStatus())){ return goal; }
            if (!ACTIVE.contains(goal.getStatus())) {
                throw new IllegalStateException("只有进行中的目标可以停止");
            }
            if (roundMapper.runningOf(goalId) != null) {
                markRunningRoundAborted(goal);
                interruptRunningGoalTurn(goal);
            }
            goal.setStatus(PAUSED);
            goal.setPhase(GoalPhase.QUEUED);
            goal.setEndReason("stopped");
            goal.setBlockedReason(null);
            goal.setWaitingReason(null);
            goal.setNextRunAt(null);
            goalMapper.updateById(goal);
            releaseLease(goal);
            emitState(goal, channel);
            log.info("[GOAL] 目标已停止: goal={}", goalId);
            return goal;
        }
    }

    /** 继续（DSH: resume）：从停下那一轮之后接着跑；受阻原因/结果一并清掉。 */
    @Transactional(rollbackFor = Exception.class)
    public Goal resume(String goalId, String uid, RunChannel channel) {
        Goal goal = own(goalId, uid);
        synchronized (lockFor(goalId)) {
            goal = reload(goalId);
            if (RUNNING.equals(goal.getStatus()) || QUEUED.equals(goal.getStatus())) {
                // 幂等「继续」：进程重启后 UI 可能显示「待恢复」但状态仍是 RUNNING。没有在飞的轮时，
                // 把下一轮时间拨到现在并放掉可能残留的旧租约，让调度器重新接手；有轮在飞则不动。
                if (roundMapper.runningOf(goalId) == null) {
                    // 只在「确实没人跟」时放租约：进程重启/心跳停了才放；租约还新鲜时别把
                    // 正在装配实例的 worker 踢掉（那会让它抢跟随位失败、白等 30 秒）。
                    if (isStale(goal)){ releaseLease(goal); }
                    goal.setNextRunAt(LocalDateTime.now());
                    goalMapper.updateById(goal);
                    emitState(goal, channel);
                }
                return goal;
            }
            if (!PAUSED.equals(goal.getStatus()) && !FAILED.equals(goal.getStatus())) {
                throw new IllegalStateException("这条目标不在暂停状态");
            }
            goal.setStatus(RUNNING);
            goal.setPhase(GoalPhase.QUEUED);
            goal.setEndReason(null);
            goal.setBlockedReason(null);
            goal.setOutcomeJson(null);
            goal.setErrorClass(null);
            goal.setWaitingReason(null);
            goal.setAttempt(0);
            goal.setNextRunAt(LocalDateTime.now());
            goalMapper.updateById(goal);
            emitState(goal, channel);
            log.info("[GOAL] 目标继续: goal={} 已跑 {} 轮", goalId, goal.getTurnCounter());
            return goal;
        }
    }

    /** 改目标原文（DSH: edit）：版本递增；正在跑的下一轮用新原文，在飞那一轮不受影响。 */
    @Transactional(rollbackFor = Exception.class)
    public Goal edit(String goalId, String uid, String objective, RunChannel channel) {
        Goal goal = own(goalId, uid);
        String text = GoalTexts.normalizeObjective(objective);
        synchronized (lockFor(goalId)) {
            goal = reload(goalId);
            // 未完成（FAILED）也允许直接改：用户最常见的动作就是「改一下再试」，
            // 先逼他点一次继续再看原文，等于把一件事拆成两步。保存后自动继续。
            if (!CURRENT.contains(goal.getStatus()) && !FAILED.equals(goal.getStatus())) {
                throw new IllegalStateException("这条目标已经结束了，改不了");
            }
            boolean revive = FAILED.equals(goal.getStatus());
            goal.setObjective(text);
            goal.setObjectiveVersion(goal.getObjectiveVersion() == null ? 1 : goal.getObjectiveVersion() + 1);
            GoalContinuation c = continuation(goal);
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
                goal.setStatus(RUNNING);
                goal.setPhase(GoalPhase.QUEUED);
                goal.setEndReason(null);
                goal.setBlockedReason(null);
                goal.setWaitingReason(null);
                goal.setOutcomeJson(null);
                goal.setErrorClass(null);
                goal.setAttempt(0);
            }
            if (ACTIVE.contains(goal.getStatus())) {
                goal.setNextRunAt(LocalDateTime.now());
            }
            goalMapper.updateById(goal);
            emitState(goal, channel);
            log.info("[GOAL] 目标已改订: goal={} v={}", goalId, goal.getObjectiveVersion());
            return goal;
        }
    }

    /** 取消（DSH: cancel）：结束这次推进并留痕——目标条收起，终态卡留在消息流里，
     *  过程账本与历史内容全部可回看。与「删除记录」分开：取消不是抹掉。 */
    @Transactional(rollbackFor = Exception.class)
    public Goal cancel(String goalId, String uid, RunChannel channel) {
        Goal goal = own(goalId, uid);
        synchronized (lockFor(goalId)) {
            goal = reload(goalId);
            // 已完成/已取消没有「取消」可说；但 FAILED（未完成）仍算用户管着的活目标，
            // 条子上给着「取消目标」就必须真的能取消——不能悄悄收到一条空操作。
            if (!FAILED.equals(goal.getStatus()) && TERMINAL.contains(goal.getStatus())) {
                return goal;
            }
            interruptRunningRound(goal);
            finish(goal, CANCELLED, "cancelled", channel);
            log.info("[GOAL] 目标已取消: goal={} 已跑 {} 轮", goalId, GoalTexts.nz(goal.getTurnCounter()));
            return goal;
        }
    }

    /** 删除记录（DSH: delete）：只有终态可删；界面/回显一并消失，历史与已跑出来的内容仍留在会话里。 */
    @Transactional(rollbackFor = Exception.class)
    public Goal deleteRecord(String goalId, String uid, RunChannel channel) {
        Goal goal = own(goalId, uid);
        synchronized (lockFor(goalId)) {
            goal = reload(goalId);
            if (!TERMINAL.contains(goal.getStatus())) {
                throw new IllegalStateException("目标还在推进：请先取消目标，再删除记录");
            }
            interruptRunningRound(goal);
            finish(goal, CANCELLED, "cleared", channel);
            log.info("[GOAL] 目标记录已删除: goal={}", goalId);
            return goal;
        }
    }

    /** 打断正在跑的目标轮（停止/删除/让位用户时；实例不在本进程时静默跳过）。 */
    private void interruptRunningGoalTurn(Goal goal) {
        abortGuard.interruptRunningGoalTurn(goal);
    }

    /** 结束前把在飞的那一轮收掉（见 {@link GoalAbortGuard#interruptRunningRound}）。 */
    private void interruptRunningRound(Goal goal) {
        abortGuard.interruptRunningRound(goal);
    }

    private void markTurnAborted(String turnId) {
        abortGuard.markTurnAborted(turnId);
    }

    private void markRunningRoundAborted(Goal goal) {
        abortGuard.markRunningRoundAborted(goal);
    }

    /**
     * 这一轮真的收场了，摘掉叫停标记（见 {@link GoalAbortGuard#clearTurnAbort}）。
     */
    public void clearTurnAbort(String turnId) {
        abortGuard.clearTurnAbort(turnId);
    }

    /**
     * 这一轮目标轮是不是已经被叫停（应当尽快退出、不再产生任何交付），
     * 判据见 {@link GoalAbortGuard#goalTurnAborted}。
     */
    public boolean goalTurnAborted(String turnId) {
        return abortGuard.goalTurnAborted(turnId);
    }

    // ==================== 调度器钩子 ====================

    // ==================== 租约抢占/续租/恢复（委托 GoalLeaseReclaimer） ====================

    /** 抢一批可调度的目标（条件 UPDATE，affected=1 才算抢到）。 */
    public List<Goal> claimReady(String owner, int limit) {
        return reclaimer.claimReady(owner, limit);
    }

    /** 续租：调度器每跳续一次，进程卡住时租约自然过期。 */
    public void renewLeases(String owner) {
        reclaimer.renewLeases(owner);
    }

    /**
     * 回收过期租约：崩溃/换副本后把「有人拿着租约但心跳断了」的目标重新接管
     * （实现见 {@link GoalLeaseReclaimer#recoverExpiredLeases}）。
     */
    public void recoverExpiredLeases(String owner) {
        reclaimer.recoverExpiredLeases(reclaimerHost, owner);
    }

    /** 回收协作者需要回填的动作（发帧/放租约/加锁/重读）。 */
    private final GoalLeaseReclaimer.Host reclaimerHost = new GoalLeaseReclaimer.Host() {
        @Override
        public void emitState(Goal goal, RunChannel channel) {
            GoalService.this.emitState(goal, channel);
        }

        @Override
        public void releaseLease(Goal goal) {
            GoalService.this.releaseLease(goal);
        }

        @Override
        public void releaseLease(String goalId, String owner) {
            GoalService.this.releaseLease(goalId, owner);
        }

        @Override
        public ReentrantLock lockFor(String id) {
            return GoalService.this.lockFor(id);
        }

        @Override
        public Goal reload(String goalId) {
            return GoalService.this.reload(goalId);
        }
    };

    /**
     * 调度器抢到租约后真正起一轮（在 worker 线程里跑）。
     * <p>抢到租约只代表「这条目标归我」，这里再复查状态与预算，然后建轮次行、生成提示词、
     * 交给引擎。引擎异步 submit + 跟随；轮次收尾走 {@link #onRoundSettled}。
     */
    public void runClaimed(Goal claimed, String owner) {
        Goal goal;
        try {
            goal = reload(claimed.getId());
        } catch (IllegalArgumentException e) {
            releaseLease(claimed.getId(), owner);
            return;
        }
        if (goal == null || !owner.equals(goal.getLeaseOwner())){ return; }
        if (!ACTIVE.contains(goal.getStatus())) {
            releaseLease(goalId(goal), owner);
            return;
        }
        if (WAITING_APPROVAL.equals(goal.getStatus()) || WAITING_EVENT.equals(goal.getStatus())) {
            // 等待态只能由人工/外部事件推动；调度器不反复抢它。把 next_run_at 清掉，
            // 避免每个节拍都抢一次再原样放回（空转 + 日志噪音）。
            goal.setNextRunAt(null);
            goalMapper.updateById(goal);
            releaseLease(goalId(goal), owner);
            return;
        }
        String budget = hardBudgetExceeded(goal);
        if (budget != null) {
            fail(goal, FAILED, "budget", budget, null);
            releaseLease(goalId(goal), owner);
            return;
        }
        try {
            launchRound(goal);
        } catch (Exception e) {
            log.warn("[GOAL] 起轮失败: goal={} {}", goalId(goal), e.toString());
            markContinueFailed(goal, e.getMessage());
            releaseLease(goalId(goal), owner);
        }
    }

    /** 建轮次行 + 生成提示词 + 交给引擎。调用方需持有租约。 */
    private void launchRound(Goal goal) {
        synchronized (lockFor(goal.getId())) {
            Goal fresh;
            try {
                fresh = reload(goal.getId());
            } catch (IllegalArgumentException e) {
                releaseLease(goal);
                return;
            }
            if (!ACTIVE.contains(fresh.getStatus())) {
                // 抢到租约之后、起轮之前被用户停止/删除：直接放掉，不再起一轮没人要的。
                releaseLease(fresh);
                return;
            }
            try {
                launchRoundLocked(fresh);
            } catch (RuntimeException e) {
                // 起轮中途炸了（提示词/建行/提交）：会话锁还回去，否则这条会话在租约期内发不出新问题
                releaseSession(fresh.getSessionId());
                throw e;
            }
        }
    }

    private void launchRoundLocked(Goal goal) {
        launcher.launchLocked(launcherHost, goal);
    }

    /** 起跑协作者需要回填的动作（驱动/锁/收尾/预算提示）。 */
    private final GoalRoundLauncher.Host launcherHost = new GoalRoundLauncher.Host() {
        @Override
        public GoalTurnDriver driver() {
            return turnDriver;
        }

        @Override
        public void releaseLease(Goal goal) {
            GoalService.this.releaseLease(goal);
        }

        @Override
        public boolean acquireSession(String sessionId) {
            return GoalService.this.acquireSession(sessionId);
        }

        @Override
        public void releaseSession(String sessionId) {
            GoalService.this.releaseSession(sessionId);
        }

        @Override
        public void markContinueFailed(Goal goal, String reason) {
            GoalService.this.markContinueFailed(goal, reason);
        }

        @Override
        public void fail(Goal goal, String status, String reason, String detail, RunChannel channel) {
            GoalService.this.fail(goal, status, reason, detail, channel);
        }

        @Override
        public void onRoundSettled(String sessionId, String userId, String turnId, long machineMs,
                                   int toolCalls, RunChannel channel, String answer,
                                   boolean healthy, boolean stopped, String failure) {
            GoalService.this.onRoundSettled(sessionId, userId, turnId, machineMs, toolCalls, channel,
                    answer, healthy, stopped, failure);
        }

        @Override
        public String budgetNote(Goal goal) {
            return GoalService.this.budgetNote(goal);
        }

        @Override
        public int leaseSeconds() {
            return GoalService.this.leaseSeconds();
        }
    };

    /** 抢会话轮锁；未绑定（单测/降级）时保持旧行为——不拦。 */
    private boolean acquireSession(String sessionId) {
        SessionGate gate = this.sessionGate;
        if (gate == null || sessionId == null || sessionId.isBlank()){ return true; }
        try {
            boolean ok = gate.acquire(sessionId);
            if (ok){ gateHeld.add(sessionId); }
            return ok;
        } catch (RuntimeException e) {
            log.warn("[GOAL] 抢占会话轮锁失败 session={}: {}", sessionId, e.toString());
            return false;
        }
    }

    /** 引擎在跟随位重试支路上重抢会话锁（首次由起轮路径抢，等位期间已还给用户轮）。 */
    public boolean acquireSessionForTurn(String sessionId) {
        return acquireSession(sessionId);
    }

    // ==================== 轮次结算 ====================

    /**
     * 一轮收尾（引擎在跟随循环里调）。记账 → 判完成/受阻 → 核验 → 排下一轮。
     *
     * @param turnId   应用层轮号 {@code goal:{id}:{n}}
     * @param answer   本轮最终正文（判兼容 marker 用）
     * @param healthy  这一轮是否正常跑完
     * @param stopped  用户是否按了停止
     * @param failure  失败原因（healthy=false 时）
     */
    public void onRoundSettled(String sessionId, String userId, String turnId, long machineMs,
                               int toolCalls, RunChannel channel, String answer, boolean healthy,
                               boolean stopped, String failure) {
        settler.settle(new GoalRoundSettler.SettleCtx(settlerHost, sessionId, userId, turnId, machineMs,
                toolCalls, channel, answer, healthy, stopped, failure, null, null));
    }

    /** 收尾协作者需要回填给本类的动作（发帧/放租约/读目标/同一把锁）。 */
    private final GoalRoundSettler.Host settlerHost = new GoalRoundSettler.Host() {
        @Override
        public Goal get(String goalId) {
            return GoalService.this.get(goalId);
        }

        @Override
        public void emitState(Goal goal, RunChannel channel) {
            GoalService.this.emitState(goal, channel);
        }

        @Override
        public void releaseLease(Goal goal) {
            GoalService.this.releaseLease(goal);
        }

        @Override
        public GoalTerminalWriter.SideEffects fx() {
            return terminalFx;
        }

        @Override
        public void onUserTurnEnd(String sessionId, String userId, String endedTurnId) {
            GoalService.this.onUserTurnEnd(sessionId, userId, endedTurnId);
        }

        @Override
        public java.util.concurrent.locks.ReentrantLock lockFor(String id) {
            return GoalService.this.lockFor(id);
        }
    };

    /**
     * 用户自己那一轮开跑时调用：后台目标轮还在飞就让位（用户优先），目标转暂停。
     * <p>没有在飞的目标轮就不动——目标在队列里等调度，不需要为用户的一句话让位。
     */
    public boolean noteUserTurn(String sessionId, String uid, RunChannel channel) {
        Goal goal = currentGoal(sessionId);
        if (goal == null || !ACTIVE.contains(goal.getStatus())){ return false; }
        if (roundMapper.runningOf(goal.getId()) == null){ return false; }
        synchronized (lockFor(goal.getId())) {
            goal = reload(goal.getId());
            if (!ACTIVE.contains(goal.getStatus())){ return false; }
            // 先落「叫停」标记再喊 interrupt：interrupt 是协作式的，轮挂在一张审批卡上时
            // 框架那边没有活着的 run 可打断；跟随循环靠这个标记在下一拍退出。
            markRunningRoundAborted(goal);
            interruptRunningGoalTurn(goal);
            goal.setStatus(PAUSED);
            goal.setPhase(GoalPhase.QUEUED);
            goal.setEndReason("preempted");
            goal.setNextRunAt(null);
            goalMapper.updateById(goal);
            releaseLease(goal);
            emitState(goal, channel);
            log.info("[GOAL] 用户插话，目标循环让位转暂停: goal={}", goal.getId());
            return true;
        }
    }

    /**
     * 用户那一轮收尾后接上目标（不再直接起轮，只把下一轮时间拨到现在，由调度器接手）。
     * <p>让位停下的目标在这里自动恢复，用户不必手动点继续。
     */
    public void onUserTurnEnd(String sessionId, String uid, String endedTurnId) {
        Goal goal = currentGoal(sessionId);
        if (goal == null){ return; }
        synchronized (lockFor(goal.getId())) {
            goal = reload(goal.getId());
            if (goal == null){ return; }
            boolean preempted = PAUSED.equals(goal.getStatus()) && "preempted".equals(goal.getEndReason());
            if (preempted) {
                goal.setStatus(RUNNING);
                goal.setPhase(GoalPhase.QUEUED);
                goal.setEndReason(null);
                log.info("[GOAL] 用户那一轮结束，目标自动接上: goal={}", goal.getId());
            }
            // 只有「在跑/已入队」的目标才接下一轮；用户自己停的、受阻的、无进展停下的都不许被
            // 一次普通聊天悄悄恢复——那会把用户的刹车撤销掉。
            if (!RUNNING.equals(goal.getStatus()) && !QUEUED.equals(goal.getStatus())){ return; }
            if (goal.getNextRunAt() == null && roundMapper.runningOf(goal.getId()) == null) {
                goal.setNextRunAt(LocalDateTime.now());
            }
            goalMapper.updateById(goal);
            releaseLease(goal);
            emitState(goal, null);
        }
    }

    /** 后台轮被用户打断/自行失败：目标转 PAUSED（不是终态——回来可续）。 */
    public void markContinueFailed(Goal goal, String reason) {
        if (goal == null){ return; }
        synchronized (lockFor(goal.getId())) {
            Goal fresh;
            try {
                fresh = reload(goal.getId());
            } catch (IllegalArgumentException e) {
                return;
            }
            if (TERMINAL.contains(fresh.getStatus())){ return; }
            // 用户已经先一步停止/删除：不要用「后台轮没起来」把用户的动作覆盖掉。
            if (PAUSED.equals(fresh.getStatus()) && !"turn-failed".equals(fresh.getEndReason())){ return; }
            GoalRound running = roundMapper.runningOf(fresh.getId());
            if (running != null) {
                running.setStatus(GoalRound.FAILED);
                running.setEndedAt(LocalDateTime.now());
                running.setErrorClass(GoalErrorClass.of(reason).name());
                running.setSummary(GoalTexts.clip(reason, MAX_SUMMARY_CHARS));
                roundMapper.updateById(running);
            }
            fresh.setStatus(PAUSED);
            fresh.setPhase(GoalPhase.QUEUED);
            fresh.setEndReason("turn-failed");
            fresh.setBlockedReason(GoalTexts.clip(reason, MAX_BLOCKED_CHARS));
            fresh.setErrorClass(GoalErrorClass.of(reason).name());
            fresh.setNextRunAt(null);
            fresh.setOutcomeJson(GoalOutcome.of("FAILED", "turn-failed",
                    reason == null ? "目标轮未正常启动" : reason).toJson());
            goalMapper.updateById(fresh);
            releaseLease(fresh);
            emitState(fresh, null);
            log.warn("[GOAL] 后台续跑没起来: goal={} {}", fresh.getId(), reason);
        }
    }

    /** 这个轮号是不是「完成检查轮」（引擎据此收窄工具面）。 */
    public boolean isCompletionCheck(String turnId) {
        if (!GoalTexts.isGoalTurn(turnId)){ return false; }
        Goal goal = get(GoalTexts.goalIdOfTurn(turnId));
        if (goal == null){ return false; }
        GoalContinuation c = continuation(goal);
        return c != null && c.isCompletionCheck();
    }

    /** 目标轮是否还能提交（提交前复查：目标可能刚被用户删掉/停掉）。 */
    public boolean runnable(Goal goal) {
        if (goal == null){ return false; }
        Goal fresh = goalMapper.selectById(goal.getId());
        return fresh != null && ACTIVE.contains(fresh.getStatus())
                && (GoalPhase.EXECUTING.equals(fresh.getPhase())
                    || GoalPhase.COMPLETION_CHECK.equals(fresh.getPhase()));
    }

    // ==================== 模型工具入口 ====================

    /**
     * {@code goal_submit}：记录完成/受阻申请。不改终态——核验在轮次收尾做。
     *
     * @param turnId 当前轮号（从 AgentxTurnSlot 取）
     */
    /** goal_submit 的申请载荷：结论摘要 + 证据 + 剩余缺口 + 受阻说明。 */
    public record Proposal(String turnId, String summary, String evidenceJson, String remainingJson,
                           Boolean blocked, String blockedReason) {
    }

    public String recordProposal(Proposal proposal) {
        return recordProposal(proposal.turnId(), proposal.summary(), proposal.evidenceJson(),
                proposal.remainingJson(), proposal.blocked(), proposal.blockedReason());
    }

    public String recordProposal(String turnId, String summary, String evidenceJson,
                                 String remainingJson, Boolean blocked, String blockedReason) {
        GoalRound round = turnId == null ? null : roundMapper.byTurnId(turnId);
        if (round == null){ return "当前没有进行中的目标轮次，目标申请未记录。"; }
        // 执行期鉴权（对齐 DSH 的 authority-at-execution）：只认「还在跑的目标 + 还在跑的这一轮」。
        // 少了这两道，用户取消/停止之后，在飞的那一轮仍能把「已完成」写进来——线上就出现过
        // 取消 4 秒后目标照跑、17:50 照收完成申请、17:52 照发交付正文。
        if (!GoalRound.RUNNING.equals(round.getStatus())) {
            return "这一轮已经结束（被叫停或已收尾），目标申请未记录。";
        }
        Goal owner = get(round.getGoalId());
        if (owner == null || !ACTIVE.contains(owner.getStatus())) {
            return "目标已结束，目标申请未记录。";
        }
        GoalProposal p = new GoalProposal();
        p.setSummary(GoalTexts.clip(summary, MAX_PROPOSAL_SUMMARY_CHARS));
        p.setBlocked(Boolean.TRUE.equals(blocked));
        p.setBlockedReason(GoalTexts.clip(blockedReason, MAX_SUMMARY_CHARS));
        p.setRoundN(round.getN());
        p.setEvidence(GoalTexts.parseEvidence(evidenceJson));
        p.setRemaining(GoalTexts.parseList(remainingJson));
        round.setProposalJson(p.toJson());
        round.setSummary(GoalTexts.clip(summary, MAX_SUMMARY_CHARS));
        roundMapper.updateById(round);
        sessionEventService.appendForGoal(owner, turnId, "deep_verify",
                JSON.toJSONString(Map.of(
                        "blocked", p.isBlocked(),
                        "summary", p.getSummary() == null ? "" : p.getSummary(),
                        "evidence", p.getEvidence().size(),
                        "remaining", p.getRemaining().size())));
        if (p.isBlocked()) {
            return "已记录受阻申请。平台会在本轮收尾时判定是否暂停目标；不要为了让目标停下而把未完成说成完成。";
        }
        return "已收到完成申请（证据 " + p.getEvidence().size() + " 条）。平台会逐条核验；"
                + "未通过的缺口会进入下一轮。不要再重复提交同一份申请。";
    }

    /**
     * {@code goal_note}：记录计划/事实/产物/阶段。跨轮续跑只认这份状态，不认聊天历史。
     */
    /** goal_note 的记录载荷：计划/事实/产物/阶段/交付说明/剩余缺口（跨轮续跑只认这份状态）。 */
    public record NoteRecord(String turnId, String planJson, String factsJson, String artifactsJson,
                             String stage, String summary, String remainingJson) {
        /** 无「剩余缺口」表态的快捷构造（普通轮次）。 */
        public NoteRecord(String turnId, String planJson, String factsJson, String artifactsJson,
                          String stage, String summary) {
            this(turnId, planJson, factsJson, artifactsJson, stage, summary, null);
        }
    }

    public String recordNote(NoteRecord note) {
        return recordNote(note.turnId(), note.planJson(), note.factsJson(), note.artifactsJson(),
                note.stage(), note.summary(), note.remainingJson());
    }

    /**
     * @param remainingJson 未完成/缺口（JSON 数组）；传空数组=明确回答“没有剩余缺口”，
     *                      传 null=本轮不表态（完成检查轮会据此判断模型有没有回答）
     */
    public String recordNote(String turnId, String planJson, String factsJson, String artifactsJson,
                             String stage, String summary, String remainingJson) {
        GoalRound round = turnId == null ? null : roundMapper.byTurnId(turnId);
        if (round == null){ return "当前没有进行中的目标轮次，记录未保存。"; }
        Goal goal = get(round.getGoalId());
        if (goal == null){ return "当前没有进行中的目标轮次，记录未保存。"; }
        // 与 goal_submit 同一道执行期鉴权：终态目标的轮不得再改跨轮续跑状态
        if (!ACTIVE.contains(goal.getStatus()) || !GoalRound.RUNNING.equals(round.getStatus())) {
            return "目标已结束，记录未保存。";
        }
        synchronized (lockFor(goal.getId())) {
            goal = reload(goal.getId());
            GoalContinuation c = continuation(goal);
            c.merge(GoalTexts.parseList(planJson), GoalTexts.parseList(factsJson), GoalTexts.parseList(artifactsJson),
                    GoalTexts.normalizeStage(stage), summary);
            if (remainingJson != null) {
                c.getGaps().clear();
                c.getGaps().addAll(GoalTexts.parseList(remainingJson));
                c.normalized();
            }
            goal.setContinuationJson(c.toJson());
            goalMapper.updateById(goal);
            sessionEventService.appendForGoal(goal, turnId, "deep_note", JSON.toJSONString(Map.of(
                            "stage", c.getStage(),
                            "plan", c.getPlan().size(),
                            "facts", c.getFacts().size(),
                            "artifacts", c.getArtifacts().size(),
                            "remaining", c.getGaps().size(),
                            "completionCheck", c.isCompletionCheck(),
                            // 过程抽屉按轮读的那句交付说明：没有它时间线只剩「第 N 轮」，
                            // 用户点进来还是看不出这一轮做了什么。空串而不是 null（Map.of 不收 null）
                            "summary", c.getLastSummary() == null ? "" : c.getLastSummary())));
        }
        return "已记录。";
    }

    // ==================== 模型上下文 ====================

    /** 用户交互轮拼进模型输入的一句目标上下文；没有当前目标时返回空串。 */
    public String contextNoteFor(String sessionId) {
        Goal goal = currentGoal(sessionId);
        return goal == null ? "" : promptBuilder.contextNote(goal);
    }

    // ==================== 查询 ====================

    public Goal currentGoal(String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return null; }
        try {
            Goal goal = goalMapper.selectOne(new LambdaQueryWrapper<Goal>()
                    .eq(Goal::getSessionId, sessionId)
                    .in(Goal::getStatus, CURRENT)
                    .orderByDesc(Goal::getCreatedAt)
                    .last("limit 1"));
            return GoalTexts.normalize(goal);
        } catch (Exception e) {
            log.warn("[GOAL] 当前目标查询失败: session={} {}", sessionId, e.getMessage());
            return null;
        }
    }

    /** 当前/最近一条目标（右栏与目标条回显，读 DB 不读框架） */
    public Goal latestGoal(String sessionId) {
        return viewAssembler.latestGoal(sessionId);
    }

    public Goal get(String goalId) {
        return GoalTexts.normalize(goalId == null ? null : goalMapper.selectById(goalId));
    }

    /** 当前目标（恢复端点用）。 */
    public GoalPendingVo pending(String sessionId, String uid) {
        return viewAssembler.pending(sessionId, currentGoal(sessionId));
    }

    /** 目标过程账本（按 goal_id 聚合；过程面板深链/断线增量用）。 */
    public List<GoalEventVo> goalEvents(String sessionId, String userId, String goalId) {
        return goalEvents(sessionId, userId, goalId, 0);
    }

    public List<GoalEventVo> goalEvents(String sessionId, String userId, String goalId, long afterId) {
        List<SessionEvent> rows = sessionEventService.listByGoalAfter(sessionId, userId, goalId, afterId, 0);
        List<GoalEventVo> out = new ArrayList<>();
        for (SessionEvent e : rows) {
            out.add(new GoalEventVo(
                    e.getId(),
                    e.getType(),
                    e.getTurnId(),
                    e.getPayload(),
                    e.getCreatedAt() == null ? null : e.getCreatedAt().toString()));
        }
        return out;
    }

    /** 前端视图模型（右栏、目标条、deep_state 帧共用同一份，实现见 {@link GoalViewAssembler}）。 */
    public GoalVo view(Goal goal) {
        return viewAssembler.view(goal);
    }

    /** 是否「待恢复」（租约/心跳判据的唯一出口，见 {@link GoalViewAssembler#isStale}）。 */
    boolean isStale(Goal goal) {
        return viewAssembler.isStale(goal);
    }

    // ==================== 帧 ====================

    /** deep_state：账本（带 goal_id）+ 通道或总线。 */
    public void emitState(Goal goal, RunChannel channel) {
        String frame = JSON.toJSONString(view(goal));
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
    }

    /** deep_turn：后台轮开跑（进账本不进镜像——它是帧不是状态）。 */
    public void emitTurn(Goal goal, int n, String turnId, RunChannel channel) {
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
    }

    // ==================== 内部：完成/失败 ====================

    // ==================== 终态/暂停写入（委托 GoalTerminalWriter） ====================

    private void complete(Goal goal, GoalRound round, GoalProposal proposal, GoalVerdict verdict,
                          RunChannel channel) {
        terminalWriter.complete(new GoalTerminalWriter.CompleteCtx(
                goal, round, proposal, verdict, channel, terminalFx));
    }

    private void pauseBlocked(Goal goal, GoalRound round, String reason, RunChannel channel) {
        terminalWriter.pauseBlocked(goal, reason, channel, terminalFx);
    }

    private void pauseNoProgress(Goal goal, GoalContinuation c, RunChannel channel) {
        terminalWriter.pauseNoProgress(goal, c, channel, terminalFx);
    }

    private void pauseCompletionUnconfirmed(Goal goal, GoalContinuation c, RunChannel channel) {
        terminalWriter.pauseCompletionUnconfirmed(goal, c, channel, terminalFx);
    }

    private void fail(Goal goal, String status, String reason, String detail, RunChannel channel) {
        terminalWriter.fail(new GoalTerminalWriter.FailCtx(goal, status, reason, detail, channel, terminalFx));
    }

    private void handleFailure(Goal goal, GoalRound round, String failure, RunChannel channel) {
        terminalWriter.handleFailure(goal, round, failure, channel, terminalFx);
    }

    // ==================== 内部：进展/预算/续跑上下文 ====================

    private GoalContinuation continuation(Goal goal) {
        return GoalTexts.continuationOf(goal);
    }

    private String budgetNote(Goal goal) {
        double ratio = budgetRatio(goal);
        if (ratio >= settings.softBudgetRatio()) {
            return "预算已用 " + Math.round(ratio * 100) + "%。本轮优先交付可交付部分，"
                    + "在 goal_note 里写清 remaining/gaps；不要开启新的探索分支。";
        }
        return null;
    }

    private String hardBudgetExceeded(Goal goal) {
        if (GoalTexts.nz(goal.getTurnCounter()) >= GoalSettings.MAX_ROUNDS) {
            return "轮次预算已用完（" + GoalSettings.MAX_ROUNDS + " 轮）";
        }
        return null;
    }

    private double budgetRatio(Goal goal) {
        return Math.min(1.0, (double) GoalTexts.nz(goal.getTurnCounter()) / GoalSettings.MAX_ROUNDS);
    }

    /** 用户取消/删除：落终态、写 Outcome、释放租约（实现见 {@link GoalTerminalWriter#finish}）。 */
    private void finish(Goal goal, String status, String endReason, RunChannel channel) {
        terminalWriter.finish(goal, status, endReason, channel, terminalFx);
    }

    // ==================== 内部：租约/锁 ====================

    private void releaseLease(Goal goal) {
        if (goal == null || goal.getLeaseOwner() == null){ return; }
        releaseLease(goal.getId(), goal.getLeaseOwner());
        goal.setLeaseOwner(null);
        goal.setLeaseUntil(null);
    }

    private void releaseLease(String goalId, String owner) {
        try {
            goalMapper.releaseLease(goalId, owner);
        } catch (Exception e) {
            log.warn("[GOAL] 释放租约失败 goal={}: {}", goalId, e.getMessage());
        }
    }

    private int leaseSeconds() {
        return settings.leaseSeconds();
    }

    private ReentrantLock lockFor(String id) {
        return locks.computeIfAbsent(id == null ? "" : id, k -> new ReentrantLock());
    }

    private Goal reload(String goalId) {
        Goal fresh = GoalTexts.normalize(goalMapper.selectById(goalId));
        if (fresh == null){ throw new IllegalArgumentException("目标不存在"); }
        return fresh;
    }

    private Goal own(String goalId, String uid) {
        Goal goal = get(goalId);
        if (goal == null){ throw new IllegalArgumentException("目标不存在"); }
        if (uid != null && !uid.isBlank() && goal.getUserId() != null
                && !goal.getUserId().equals(uid)) {
            throw new IllegalStateException("只有发起人可以操作这条目标");
        }
        return goal;
    }

    // ==================== 内部：杂项 ====================

    /** 老行归一（只读内存，不写库）：把历史的中间态与终态映射到当前状态机。 */














    // ==================== 小件 ====================

    private static String goalId(Goal goal) {
        return goal == null ? null : goal.getId();
    }



}
