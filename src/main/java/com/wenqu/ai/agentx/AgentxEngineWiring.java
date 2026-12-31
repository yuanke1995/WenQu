package com.wenqu.ai.agentx;

import org.springframework.stereotype.Component;
import com.wenqu.ai.run.RunLiveControl;
import com.wenqu.ai.agentx.team.TeamMemberLiveFeed;
import com.wenqu.ai.agentx.team.TeamInboxLedger;
import com.wenqu.ai.agentx.team.TeamWakeCoordinator;
import com.wenqu.ai.agentx.team.TeamWakeService;
import com.wenqu.ai.agentx.team.WenquRedisMessageBus;
import com.wenqu.ai.agentx.team.WenquTeamGateway;
import com.wenqu.ai.engine.ChatEngineFactory;
import com.wenqu.ai.service.chat.ChatService;
import com.wenqu.ai.service.goal.GoalService;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.service.chat.SteerQueueService;
import lombok.RequiredArgsConstructor;

/**
 * 框架引擎装配后的接线：直播、团队框架、插话队列、目标续跑、轮锁与启动自检。
 * <p>从 {@code AgentxConfiguration} 抽出，接线顺序与原配置类构造器保持一致。
 */
@Component
@RequiredArgsConstructor
public class AgentxEngineWiring {

    private final ChatEngineFactory factory;
    private final WenquAgentxTools tools;
    private final TeamMemberLiveFeed teamLiveFeed;
    private final WenquTeamGateway teamGateway;
    private final WenquRedisMessageBus teamBus;
    private final TeamWakeService teamWakeService;
    private final TeamWakeCoordinator teamWakeCoordinator;
    private final TeamInboxLedger teamInboxLedger;
    private final ChatService chatService;
    private final SteerQueueService steerQueueService;
    private final GoalService goalService;
    private final RunLiveControl runtime;
    private final FrameworkSessions sessions;
    private final ModelRegistryService modelRegistry;
    private final AgentxFollowService followService;

    public void wire(AgentscopeChatEngine engine) {
        // 后台轮直播：成员轮（框架唤醒）与子助手分支（分支执行器）都是 headless 轮，
        // 共用同一个直播台——成员会话页订阅它，父轮的派遣卡也订阅它（拿子轮逐字正文）。
        engine.bindMemberLiveFeed(teamLiveFeed);
        tools.bindLiveFeed(teamLiveFeed);
        factory.bindFramework(engine);
        // 智能体团队框架化：引擎接上框架 TeamClient 门面 + Redis 总线；成员被 mailbox 消息唤醒时，
        // 由 TeamWakeService 走与分支执行器同一个 chatService.chat 入口起一轮。
        engine.bindTeamFramework(teamGateway, teamBus);
        // 唤醒调度收口：框架唤醒信号 → 唯一调度器（按收件箱余量决定是否起轮）；
        // 收件箱 drain → 账本置 APPLIED 并过滤已取消项；起轮走 tryTeamWake（抢不到锁不落拒绝气泡）。
        teamBus.bindWakeup(teamWakeCoordinator::onWakeup);
        teamBus.bindInboxDrain(teamInboxLedger::onDrain);
        teamWakeService.bindRunner(chatService::tryTeamWake);
        // 插话待发队列的唤醒口：只在框架 inbox/opened（run 真活着）时 drain，绝不 submit 新一轮
        engine.bindSteerQueue(steerQueueService);
        // 目标模式跨轮续跑的发起口：控制流归框架，问渠只数轮数——续跑轮由引擎 submit + 跟随
        // （幂等键 goal:{goalId}:{n}，后台轮走收集型通道 + RESUME_POOL，前端按 deep_turn 自动接流）。
        // 走 submitGoalTurn 而非 continueGoalTurn 直接绑：把实例冷启动装配（sessions.open 同步重建
        // AgentScope 实例，沙盒供给/MCP/索引可达数十秒）挪出 POST /deep 请求线程，建行即回包、界面立刻可见，
        // 后台轮就绪后登记总线、前端 2.5s 轮询接流
        goalService.bindTurnDriver(followService::submitGoalTurn);
        // 目标轮与用户轮共用同一把会话轮锁（对齐 DSH「自动轮只在整个 agent 空闲时起跑」）：
        // 抢不到就让位重试，绝不并行——并行正是「插话后两轮同时输出、同一审批卡发两次」的根因。
        goalService.bindSessionGate(new GoalService.SessionGate() {
            @Override
            public boolean acquire(String sessionId) {
                return runtime.tryBeginTurn(sessionId);
            }

            @Override
            public void release(String sessionId) {
                runtime.endTurnMutex(sessionId);
            }
        });
        // 重启后的待办由引擎接回：表里有归属、框架状态在 stateStore 里，续跑是做得到的事，
        // 不该回一句「已批准」然后什么都不发生
        // 重启后的待办、以及「答完时已经没有跟随者」的待办都由引擎接回：表里有归属、框架状态在
        // stateStore 里，续跑是做得到的事，不该回一句「已批准」然后什么都不发生
        sessions.bindResume(engine);
        // 运行中插话走框架自己的会话 steer（送达点在下一次调模型之前，没收到的本轮不收尾）。
        // 按登记方向留口而不是让 agent.chat 反过来依赖本包：引擎已经用 ChatCommand/Run 执行登记这套上层类型
        // 图片能不能进模型由这里判：判据是「这条会话常驻实例所用的模型」，与正常轮 visionCapableOf 同源
        runtime.bindSteer((uid, sid, text, imgs) -> sessions.steer(uid, sid, text, imgs,
                imgs != null && !imgs.isEmpty() && modelRegistry.visionCapableOf(sessions.modelRefOf(uid, sid))));
        // 咨询子轮要的是「再起一整轮」，走的是带轮级外壳的那个入口（即时落库、会话互斥、断线续跑），
        // 而不是框架引擎的内层循环。按函数注册避免 ChatService↔agentx 构造环
        tools.bindBranchTurn(chatService::chat);
        // 启动自检：框架会话状态恒存 Redis，连不上就不该对外服务（引擎是这里 new 的，
        // 不归 Spring 管，@PostConstruct 不会跑，自检得显式做）。
        engine.requireRedisForSessionState();
        // 配置热监听同理要显式注册（@PostConstruct 在 new 出来的实例上不执行）：
        // memory.* 与目标确认等待时间变了要标脏重建常驻实例，否则「改了没生效」
        engine.registerMemoryConfigHotReload();
    }
}
