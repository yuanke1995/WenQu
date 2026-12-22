package com.wenqu.ai.agentx.team;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import com.wenqu.ai.vo.team.TeamMessageVo;
import io.agentscope.harness.agent.team.TeamClient;
import io.agentscope.harness.agent.team.TeamConflictException;
import io.agentscope.harness.agent.team.TeamMemberInfo;
import io.agentscope.harness.agent.team.TeamMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 框架团队门面的邮箱侧操作：最近消息、发消息与团队存在性判定。
 *
 * <p>从 {@link WenquTeamGateway} 拆出，行为与返回文案不变。
 */
@Slf4j
@RequiredArgsConstructor
class TeamMessagingOperations {

    private final TeamClient client;
    private final WenquMysqlBaseStore store;

    /** 最近邮箱消息（跨成员聚合，给面板消息卡）。 */
    List<TeamMessageVo> messages(String rootSessionId, int limit) {
        List<TeamMessage> msgs;
        try {
            msgs = client.listMessages(WenquTeamGateway.namespace(),
                    WenquTeamGateway.teamName(rootSessionId), Math.max(1, limit)).block();
        } catch (RuntimeException e) {
            msgs = List.of();
        }
        List<TeamMessageVo> out = new ArrayList<>();
        if (msgs == null){ return out; }
        Map<String, String> ats = store == null ? Map.of()
                : store.updatedTimes(List.of("teams", WenquTeamGateway.namespace(),
                        WenquTeamGateway.teamName(rootSessionId), "messages"),
                        msgs.stream().map(m -> String.valueOf(m.id())).toList());
        for (TeamMessage m : msgs) {
            out.add(new TeamMessageVo(m.id(), m.from(), m.to(), m.content(),
                    ats.getOrDefault(String.valueOf(m.id()), "")));
        }
        return out;
    }

    /** 面板/用户向成员发消息：走框架邮箱（写库 + TeamWakeups 唤醒）。 */
    boolean send(String rootSessionId, String from, String to, String text) {
        if (text == null || text.isBlank()){ return false; }
        try {
            client.sendMessage(WenquTeamGateway.namespace(), WenquTeamGateway.teamName(rootSessionId),
                    from == null || from.isBlank() ? WenquTeamGateway.LEAD : from, to, text).block();
            return true;
        } catch (TeamConflictException conflict) {
            return false;
        } catch (RuntimeException e) {
            log.info("[TEAM] 发消息失败 root={} to={}: {}", rootSessionId, to, e.toString());
            return false;
        }
    }

    /** 团队已存在（名册非空）判定，供引擎决定是否种名册。 */
    boolean teamExists(String rootSessionId) {
        try {
            List<TeamMemberInfo> ms = client.listMembers(WenquTeamGateway.namespace(),
                    WenquTeamGateway.teamName(rootSessionId)).block();
            return ms != null && !ms.isEmpty();
        } catch (RuntimeException e) {
            return false;
        }
    }
}
