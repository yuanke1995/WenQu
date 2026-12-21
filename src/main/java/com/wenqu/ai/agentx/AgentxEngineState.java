package com.wenqu.ai.agentx;

import com.wenqu.ai.agent.chat.SteerQueueHooks;
import com.wenqu.ai.agentx.team.TeamMemberLiveFeed;
import com.wenqu.ai.agentx.team.WenquRedisMessageBus;
import com.wenqu.ai.agentx.team.WenquTeamGateway;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 框架引擎可变装配状态：成员轮直播台、插话队列唤醒口、团队框架门面与后台目标轮集合。
 * <p>从 {@code AgentscopeChatEngine} 拆出，供各协作者共享（装配后绑定、运行期读取）。
 */
@Component
public class AgentxEngineState {

    /** 成员轮直播台（由装配层绑定）：非成员轮为 null，零开销。 */
    private volatile TeamMemberLiveFeed memberLiveFeed;
    /** 插话待发队列信号口（装配期登记）。 */
    private volatile SteerQueueHooks steerQueueHooks;
    /** 框架团队门面与 Redis 总线；测试环境可为 null。 */
    private volatile WenquTeamGateway teamGateway;
    private volatile WenquRedisMessageBus teamBus;
    /** 后台目标续跑轮在飞的「会话|轮」集合。 */
    private final Set<String> backgroundGoalTurns = ConcurrentHashMap.newKeySet();

    public void bindMemberLiveFeed(TeamMemberLiveFeed feed) {
        this.memberLiveFeed = feed;
    }

    public void bindSteerQueue(SteerQueueHooks hooks) {
        this.steerQueueHooks = hooks;
    }

    public void bindTeamFramework(WenquTeamGateway gateway, WenquRedisMessageBus bus) {
        this.teamGateway = gateway;
        this.teamBus = bus;
    }

    TeamMemberLiveFeed memberLiveFeed() {
        return memberLiveFeed;
    }

    SteerQueueHooks steerQueueHooks() {
        return steerQueueHooks;
    }

    WenquTeamGateway teamGateway() {
        return teamGateway;
    }

    WenquRedisMessageBus teamBus() {
        return teamBus;
    }

    Set<String> backgroundGoalTurns() {
        return backgroundGoalTurns;
    }
}
