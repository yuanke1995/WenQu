package com.wenqu.ai.service.goal;

import java.util.Set;
import org.springframework.stereotype.Service;
import com.wenqu.ai.agent.goal.GoalPromptBuilder;
import com.wenqu.ai.agent.goal.GoalSettings;
import com.wenqu.ai.mapper.GoalMapper;
import com.wenqu.ai.mapper.GoalRoundMapper;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.service.agents.ArtifactService;
import com.wenqu.ai.run.RunLiveEventPublisher;
import com.wenqu.ai.service.chat.SessionLiveHub;
import com.wenqu.ai.service.session.SessionEventService;
import com.wenqu.ai.service.session.SessionService;

/**
 * 目标模式的任务运行时（问渠这一侧的全部「目标」控制面）。
 *
 * <p>职责分工：
 * <ul>
 *   <li><b>调度分离</b>：状态迁移不再由「轮终回调直接起下一轮」驱动。{@link #claimReady} 由
 *       {@code GoalScheduler} 周期调用，用 DB 租约条件更新抢到唯一执行权；引擎只负责跑一轮，
 *       跑完调 {@link #onRoundSettled} 写结果。</li>
 *   <li><b>权威状态</b>：{@code GoalContinuation} 保存目标/阶段/计划/事实/产物/失败尝试/缺口，
 *       每轮提示词由 {@code GoalPromptBuilder} 从它生成，不再靠聊天历史猜进度。</li>
 *   <li><b>证据完成</b>：模型通过 {@code goal_submit} 只提交申请；{@code GoalVerifier} 逐条核验
 *       证据后才允许 {@link #ACHIEVED}。</li>
 *   <li><b>预算/进展/恢复</b>：Token/时长/工具调用/轮次硬预算；连续无进展转暂停；
 *       租约过期由 {@link #recoverExpiredLeases} 对账后恢复或转暂停。</li>
 * </ul>
 *
 * <p>对外阶段仍是四档（RUNNING/PAUSED/ACHIEVED/CANCELLED）加 FAILED 与等待态；内部阶段见
 * {@code GoalPhase}。同会话至多一条未结束目标。
 *
 * <p>具体读写/调度/帧下发实现拆在 {@code Goal*Runtime} 协作者中，公共方法签名由
 * {@link GoalServiceBase} 承载以保持对外 API 不变。
 *
 * @author yuanke
 */
@Service
public class GoalService extends GoalServiceBase {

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
     */
    public static final String GOAL_TURN_ID_PREFIX = "goal:";

    /** 目标原文产品上限（与 c_ai_goal.objective 列宽对齐，不是运营旋钮）。 */
    public static final int MAX_OBJECTIVE_CHARS = 4000;

    /**
     * 会话轮级互斥（引擎侧实现，构造期后绑）：目标轮与用户轮共用同一把锁。
     */
    public interface SessionGate {
        boolean acquire(String sessionId);

        void release(String sessionId);
    }

    /** 跨轮续跑的发起口（实现里做 submit + 跟随，见 AgentscopeChatEngine#submitGoalTurn）。 */
    public interface GoalTurnDriver {
        void continueTurn(Goal goal, String input, int n);
    }

    /** goal_submit 的申请载荷：结论摘要 + 证据 + 剩余缺口 + 受阻说明。 */
    public record Proposal(String turnId, String summary, String evidenceJson, String remainingJson,
                           Boolean blocked, String blockedReason) {
    }

    /** goal_note 的记录载荷：计划/事实/产物/阶段/交付说明/剩余缺口（跨轮续跑只认这份状态）。 */
    public record NoteRecord(String turnId, String planJson, String factsJson, String artifactsJson,
                             String stage, String summary, String remainingJson) {
        /** 无「剩余缺口」表态的快捷构造（普通轮次）。 */
        public NoteRecord(String turnId, String planJson, String factsJson, String artifactsJson,
                          String stage, String summary) {
            this(turnId, planJson, factsJson, artifactsJson, stage, summary, null);
        }
    }

    public GoalService(GoalMapper goalMapper, GoalRoundMapper roundMapper,
                       SessionEventService sessionEventService, RunLiveEventPublisher chatRunBus,
                       SessionService sessionService, ArtifactService artifactService,
                       GoalSettings settings, GoalPromptBuilder promptBuilder,
                       GoalViewAssembler viewAssembler,
                       GoalTerminalWriter terminalWriter, GoalAbortGuard abortGuard,
                       GoalRoundSettler settler, GoalLeaseReclaimer reclaimer,
                       GoalRoundLauncher launcher, SessionLiveHub sessionLiveHub) {
        super(new GoalCore(goalMapper, roundMapper, sessionEventService, sessionService,
                settings, promptBuilder, viewAssembler, terminalWriter, abortGuard, settler,
                reclaimer, launcher,
                new GoalStateRuntime(goalMapper, viewAssembler, sessionEventService, chatRunBus,
                        sessionLiveHub)));
    }
}
