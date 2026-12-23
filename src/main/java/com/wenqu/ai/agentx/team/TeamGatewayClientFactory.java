package com.wenqu.ai.agentx.team;

import com.wenqu.ai.agent.team.TeamTaskEventService;
import com.wenqu.ai.service.chat.ChatRunBus;
import com.wenqu.ai.service.chat.SessionLiveHub;
import io.agentscope.harness.agent.team.LocalTeamClient;
import io.agentscope.harness.agent.team.TeamClient;

/**
 * 组装框架团队客户端（{@link WenquTeamClient} 包住 {@link LocalTeamClient}）。
 *
 * <p>从 {@link WenquTeamGateway} 拆出：单实例约束与成员生命周期回调接线保持不变。
 */
final class TeamGatewayClientFactory {

    private TeamGatewayClientFactory() {
    }

    static TeamClient create(WenquTeamGateway gateway, WenquMysqlBaseStore store,
                             TeamTaskEventService taskEvents, ChatRunBus chatRunBus,
                             SessionLiveHub sessionLiveHub) {
        // LocalTeamClient 的消息序号是实例内 AtomicLong：必须全应用单实例，否则消息 id 撞车。
        // 外层 WenquTeamClient：旁听任务/消息变更（账本 + 实时事件）+ 承接框架 spawnMember 的成员生命周期。
        return new WenquTeamClient(new LocalTeamClient(store), taskEvents, chatRunBus,
                new WenquTeamClient.MemberController() {
                    @Override
                    public void spawn(String root, String memberName, String agentRef) {
                        gateway.spawnMemberSession(root, memberName, agentRef);
                    }

                    @Override
                    public void shutdown(String root, String memberName) {
                        gateway.shutdownMemberSession(root, memberName);
                    }

                    @Override
                    public void wake(String root, String memberName, String message) {
                        gateway.wakeMember(root, memberName, message);
                    }
                }, sessionLiveHub);
    }
}
