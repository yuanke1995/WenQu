package com.wenqu.ai.service.teamapi;

import com.wenqu.ai.agent.team.AgentTeamService;
import com.wenqu.ai.agent.team.TeamTaskEventService;
import com.wenqu.ai.agentx.team.TeamMemberLiveFeed;
import com.wenqu.ai.agentx.team.WenquTeamGateway;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.service.SessionService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;

/** 智能体团队：会话级开关、成员/消息/任务事件查询、发消息/中断/收起、成员回放与直播流。 */
@Service
@RequiredArgsConstructor
public class TeamWebService {
    private final AgentTeamService teamService;
    private final SessionService sessionService;
    private final WenquTeamGateway teamGateway;
    private final TeamTaskEventService taskEventService;
    private final TeamMemberLiveFeed liveFeed;

    public ResultJson<Map<String, Object>> isEnabled(String sessionId) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(sessionId, uid);
        return ResultJson.ok(Map.of("enabled", sessionService.isTeamEnabled(sessionId)));
    }

    public ResultJson<Map<String, Object>> setEnabled(String sessionId, boolean enabled) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(sessionId, uid);
        teamService.setEnabled(uid, sessionId, enabled);
        return ResultJson.ok(Map.of("sessionId", sessionId, "enabled", enabled));
    }

    public ResultJson<List<AgentTeamService.Member>> members(String rootId) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(rootId, uid);
        return ResultJson.ok(teamService.listMembers(rootId, uid));
    }

    public ResultJson<Object> messages(String rootId, int limit) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(rootId, uid);
        return ResultJson.ok(teamGateway.messages(rootId, Math.min(Math.max(1, limit), 100)));
    }

    public ResultJson<Map<String, Object>> send(String rootId, String member, String message) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(rootId, uid);
        boolean ok = teamGateway.send(rootId, "lead", member, message);
        return ResultJson.ok(Map.of("delivered", ok));
    }

    public ResultJson<Map<String, Object>> interrupt(String rootId, String memberSessionId) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(rootId, uid);
        boolean ok = teamService.interruptMember(uid, memberSessionId);
        return ResultJson.ok(Map.of("interrupted", ok));
    }

    public ResultJson<Map<String, Object>> drain(String rootId) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(rootId, uid);
        return ResultJson.ok(Map.of("stopped", teamService.drain(uid, rootId)));
    }

    public ResultJson<Object> memberHistory(String rootId, String memberId) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(rootId, uid);
        Session member = sessionService.sessionById(memberId);
        if (member == null || !SessionService.KIND_TEAM.equals(member.getKind())
                || !rootId.equals(member.getRootSessionId()) || !uid.equals(member.getUserId())) {
            throw new BizException(403, "该会话不是本团队的成员");
        }
        return ResultJson.ok(sessionService.getHistory(memberId));
    }

    public SseEmitter memberLive(String memberId) {
        String uid = RequestUser.uid();
        Session member = sessionService.sessionById(memberId);
        if (member == null || !SessionService.KIND_TEAM.equals(member.getKind())
                || !uid.equals(member.getUserId())) {
            throw new BizException(403, "该会话不是你的团队成员");
        }
        SseEmitter emitter = liveFeed.subscribe(memberId);
        if (emitter == null) {
            SseEmitter empty = new SseEmitter(0L);
            empty.complete();
            return empty;
        }
        return emitter;
    }

    public ResultJson<Object> tasks(String rootId) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(rootId, uid);
        return ResultJson.ok(teamGateway.tasks(rootId));
    }

    public ResultJson<Object> taskEvents(String rootId, String taskId) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(rootId, uid);
        return ResultJson.ok(taskEventService.list(rootId, taskId));
    }
}
