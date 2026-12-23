package com.wenqu.ai.agentx.team;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.team.TeamTaskEventService;
import com.wenqu.ai.service.agents.AgentService;
import com.wenqu.ai.service.chat.ChatRunBus;
import com.wenqu.ai.service.chat.SessionLiveHub;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.user.UserIdentityService;
import com.wenqu.ai.util.TenantContext;
import com.wenqu.ai.vo.team.TeamMessageVo;
import com.wenqu.ai.vo.team.TeamTasksVo;
import io.agentscope.harness.agent.team.LocalTeamClient;
import io.agentscope.harness.agent.team.TeamClient;
import io.agentscope.harness.agent.team.TeamContext;
import lombok.extern.slf4j.Slf4j;

/**
 * 框架团队底座的问渠门面：把 {@link LocalTeamClient}（框架自带任务板/邮箱/名册）与
 * {@link WenquMysqlBaseStore}（持久 BaseStore）拼起来，向引擎与控制器提供「建团队 / 名册 /
 * TeamContext / 任务图 / 邮箱」这几件薄接口。
 *
 * <p>团队领域逻辑（依赖判定、CAS 认领、解锁、邮箱、唤醒）全部在框架里；本类只做
 * 命名空间拼装、DTO 形状与「成员创建时补名册」这三件宿主必须做的事。
 *
 * @author yuanke
 */
@Component
@Slf4j
public class WenquTeamGateway {
    public static final String LEAD = "lead";

    private final TeamClient client;
    private final TeamMemberOperations memberOps;
    private final TeamTaskBoard taskBoard;
    private final TeamMessagingOperations messaging;

    public WenquTeamGateway(WenquMysqlBaseStore store, SessionService sessionService,
                            TeamTaskEventService taskEvents, ChatRunBus chatRunBus,
                            AgentService agentService,
                            TeamWakeService teamWakeService,
                            UserIdentityService userIdentityService,
                            SessionLiveHub sessionLiveHub) {
        // LocalTeamClient 的消息序号是实例内 AtomicLong：必须全应用单实例，否则消息 id 撞车。
        // 外层 WenquTeamClient：旁听任务/消息变更（账本 + 实时事件）+ 承接框架 spawnMember 的成员生命周期。
        this.client = TeamGatewayClientFactory.create(this, store, taskEvents, chatRunBus, sessionLiveHub);
        this.memberOps = new TeamMemberOperations(store, sessionService, agentService, teamWakeService,
                userIdentityService, client, new TeamLeadResolver(userIdentityService, store));
        this.taskBoard = new TeamTaskBoard(store, client, taskEvents, chatRunBus, sessionLiveHub);
        this.messaging = new TeamMessagingOperations(client, store);
    }

    public TeamClient client() {
        return client;
    }

    static String namespace() {
        String t = TenantContext.current();
        return (t == null || t.isBlank()) ? "default" : t;
    }

    /** 团队名 = 根会话 id（一棵树一个 team）。 */
    static String teamName(String rootSessionId) {
        return rootSessionId;
    }

    /** 确保团队存在并把 lead 名册种下。幂等：已存在吞掉冲突。 */
    public void ensureTeam(String rootSessionId, String leadAgentRef) {
        memberOps.ensureTeam(rootSessionId, leadAgentRef);
    }

    /** 成员创建后补一条名册（框架 TeamClient 没有 addMember，直写 BaseStore 的成员命名空间）。 */
    public void addMember(String rootSessionId, String memberName, String agentRef, String sessionId) {
        memberOps.addMember(rootSessionId, memberName, agentRef, sessionId);
    }

    /**
     * 框架 {@code team(action=spawnMember)} 的落点：建一条问渠 {@code kind=team} 持久成员会话，并补进框架名册。
     * <p>这是「control-plane」该做的事——{@code LocalTeamClient.spawnMember} 只是抛
     * “requires control-plane TeamClient”。{@code agentRef} 必须是当前根用户可读的真实智能体 id：
     * 解析失败 fail-loud 回给 lead，不再静默回落成「无 agent 成员」；未指定时才用根会话/平台默认智能体。
     */
    public void spawnMemberSession(String rootSessionId, String memberName, String agentRef) {
        memberOps.spawnMemberSession(rootSessionId, memberName, agentRef);
    }

    /** 框架 {@code team(action=shutdownMember)}：把成员标 STOPPED（会话与历史保留，可再唤醒）。 */
    public void shutdownMemberSession(String rootSessionId, String memberName) {
        memberOps.shutdownMemberSession(rootSessionId, memberName);
    }

    /**
     * 主动叫起某成员一轮。框架 {@code TeamWakeups} 只认「已实例化的 TeamsMiddleware」，
     * 刚 spawn 还没跑过的成员拿不到 hook；这里用宿主 {@link TeamWakeService} 直接把收件箱那一轮跑起来。
     */
    public void wakeMember(String rootSessionId, String memberName, String message) {
        memberOps.wakeMember(rootSessionId, memberName, message);
    }

    /** 构造某会话的 TeamContext（根=lead，成员=worker）。 */
    public TeamContext contextFor(String rootSessionId, String myRole, boolean isLead) {
        return memberOps.contextFor(rootSessionId, myRole, isLead);
    }

    /** 成员名册（供控制器/面板）：名字、会话 id、状态、agent 名。 */
    public List<Map<String, Object>> members(String rootSessionId) {
        return memberOps.members(rootSessionId);
    }

    /** 任务图 DTO（{nodes,edges}，形状对齐原 TeamTaskService.graph，前端 TeamPanel 无需改）。 */
    public TeamTasksVo tasks(String rootSessionId) {
        return taskBoard.tasks(rootSessionId);
    }

    /** 最近邮箱消息（跨成员聚合，给面板消息卡）。 */
    public List<TeamMessageVo> messages(String rootSessionId, int limit) {
        return messaging.messages(rootSessionId, limit);
    }

    /** 面板/用户向成员发消息：走框架邮箱（写库 + TeamWakeups 唤醒）。 */
    public boolean send(String rootSessionId, String from, String to, String text) {
        return messaging.send(rootSessionId, from, to, text);
    }

    /** 团队已存在（名册非空）判定，供引擎决定是否种名册。 */
    public boolean teamExists(String rootSessionId) {
        return messaging.teamExists(rootSessionId);
    }

    /**
     * 给两个任务加一条依赖（from 完成后 to 才可认领）。
     * <p>框架 {@code TeamTool.createTask} 不暴露 {@code blockedBy}、{@code TeamClient} 也没有独立的
     * addDependency，所以这里在框架的 BaseStore 任务条目上做一次 CAS 追加——只是暴露框架数据模型的
     * 一个缺口，不是另造一套任务板。返回 null=成功，否则错误文本。
     */
    public String addDependency(String rootSessionId, String fromRef, String toRef) {
        return taskBoard.addDependency(rootSessionId, fromRef, toRef);
    }
}
