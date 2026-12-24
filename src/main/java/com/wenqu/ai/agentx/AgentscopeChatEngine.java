package com.wenqu.ai.agentx;

import java.util.List;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.chat.SteerQueueHooks;
import com.wenqu.ai.agentx.team.TeamMemberLiveFeed;
import com.wenqu.ai.agentx.team.WenquRedisMessageBus;
import com.wenqu.ai.agentx.team.WenquTeamGateway;
import com.wenqu.ai.engine.ChatEngine;
import com.wenqu.ai.engine.RunChannel;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.service.workspace.EffectiveWorkspace;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;
import io.agentscope.harness.agent.session.AgentSession;

/**
 * 框架引擎：这一轮的<b>控制流完全由 AgentScope 持有</b>——推理循环、工具派发、权限判定、会话状态、
 * 待办与接续执行都由框架决定。问渠自己写的只剩四件：按本轮裁决出的模型交给框架、把框架的 Session Log
 * 翻成前端既有事件名、把问渠领域能力挂成框架工具、把框架待办接到问渠的确认端点。
 * <p>执行形态是 {@code AgentSession.submit}（常驻会话实例），不是每请求 {@code streamEvents}+close：
 * 只有前者带来待办持久化、答复后由框架找回原任务与原工具调用接续执行，以及按 {@code seq} 游标读增量
 * 事件（断线续跑的等价物）。模型切换走「换模型就重建实例并接管同一条会话」——会话能否接续不依赖实例
 * 永生：换一个全新实例、同一 {@code (userId, sessionId)} 也能读到完整历史并接着答。
 * <p>框架帮不上、必须问渠写的只有两处：RAG 检索链（框架没有问渠的多路召回，包成被调用的工具）
 * 与前端 29 个事件名的词汇差异（见 {@link #translate}）。
 * <p>本类为对外门面：装配/聊天流程/构建/续跑/目标驱动已拆给同包协作者。
 */
public class AgentscopeChatEngine implements ChatEngine, FrameworkSessions.ResumeHandler {

    /**
     * 框架侧 agentId——同时是会话事件日志物理路径的一段（{@code SessionKey#storagePath}）。
     * 建实例与换代必须同一个值，写两处就会漂成「轮转搬走的不是问答正在写的那一份」。
     */
    static final String AGENT_ID = "wenqu";

    private final AgentxEngineState state;
    private final AgentxEngineCoreShared shared;
    private final AgentxTurnDefaults defaults;
    private final AgentxChatFlowService chatFlow;
    private final AgentxFollowService followService;
    private final AgentxBuildService buildService;

    public AgentscopeChatEngine(AgentxEngineState state, AgentxEngineCoreShared shared,
                                AgentxTurnDefaults defaults, AgentxChatFlowService chatFlow,
                                AgentxFollowService followService, AgentxBuildService buildService) {
        this.state = state;
        this.shared = shared;
        this.defaults = defaults;
        this.chatFlow = chatFlow;
        this.followService = followService;
        this.buildService = buildService;
    }

    /** 绑定成员轮直播台（启动期一次）。 */
    public void bindMemberLiveFeed(TeamMemberLiveFeed feed) {
        state.bindMemberLiveFeed(feed);
    }

    /** 框架团队门面接入（AgentxConfiguration 在 new 完引擎后调用，避开构造器继续膨胀）。 */
    public void bindTeamFramework(WenquTeamGateway gateway, WenquRedisMessageBus bus) {
        state.bindTeamFramework(gateway, bus);
    }

    public void bindSteerQueue(SteerQueueHooks hooks) {
        state.bindSteerQueue(hooks);
    }

    /**
     * 启动自检：框架会话状态存储的 Redis 必须在服务对外之前就位。
     * <p>为什么要在启动时炸：会话状态没有第二落点，也没有本地文件兜底。等第一轮问答才发现
     * Redis 不通，用户看到的是「模型答得像不认识我」，而真正的原因（状态存储不通）被埋在日志里；
     * 启动时就失败能把信息直指 Redis。
     */
    void requireRedisForSessionState() {
        shared.requireRedisForSessionState();
    }

    /**
     * 记忆配置热生效：{@code memory.*} 都烤在常驻 HarnessAgent 实例里（flush 节流、consolidation 上限、
     * MEMORY.md 硬上限、日账保留期），管理员改完设置页后不重建实例就等于没改。
     * <p>监听器只标「下一轮重建」，不打断正在跑的那一轮；没有活实例的会话下次 open 本来就会按新配置建。
     */
    @jakarta.annotation.PostConstruct
    void registerMemoryConfigHotReload() {
        defaults.registerMemoryConfigHotReload();
    }

    @Override
    public String name() {
        return "agentscope";
    }

    @Override
    public void chat(ChatCommand cmd, RunChannel channel) {
        chatFlow.chat(cmd, channel);
    }

    public void continueGoalTurn(Goal goal, String input, int n) {
        followService.continueGoalTurn(goal, input, n);
    }

    public void submitGoalTurn(Goal goal, String input, int n) {
        followService.submitGoalTurn(goal, input, n);
    }

    @Override
    public AgentSession.Task resume(FrameworkSessions.ResumeReq req) {
        return followService.resume(req);
    }

    @Override
    public void follow(String sessionId, String userId, String turnId, boolean recover, String guestUid) {
        followService.follow(sessionId, userId, turnId, recover, guestUid);
    }

    static String planTextOf(Object input, String planMarkdown) {
        return AgentxTextUtil.planTextOf(input, planMarkdown);
    }

    /** 计划正文取不到时给用户的那句话（同时也是 {@code announcePending} 里「该记一条日志」的判据） */
    static final String NO_PLAN_BODY = AgentxTextUtil.NO_PLAN_BODY;

    /** ensure build-time consumers read workspace from ew (source contract); delegates to build service. */
    private String localExecutorEnvironment(ChatCommand cmd, EffectiveWorkspace ew) {
        return buildService.localExecutorEnvironment(cmd, ew);
    }

    /** 工作区根（build 期消费者口径），委托给构建服务。 */
    private List<String> workspaceRootsOf(ChatCommand cmd, EffectiveWorkspace ew) {
        return buildService.workspaceRootsOf(cmd, ew);
    }

    /** 本轮文件系统解析，委托给构建服务。 */
    private AbstractFilesystem frameworkFilesystem(ChatCommand cmd, boolean unrestrictedWrites,
                                                   boolean sandboxEnabled, EffectiveWorkspace ew) {
        return buildService.frameworkFilesystem(cmd, unrestrictedWrites, sandboxEnabled, ew);
    }
}
