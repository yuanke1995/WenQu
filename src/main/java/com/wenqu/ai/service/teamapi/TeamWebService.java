package com.wenqu.ai.service.teamapi;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.agent.hitl.HitlCardService;
import com.wenqu.ai.agent.team.AgentTeamService;
import com.wenqu.ai.agent.team.TeamTaskEventService;
import com.wenqu.ai.agentx.team.TeamInboxLedger;
import com.wenqu.ai.agentx.team.TeamMemberLiveFeed;
import com.wenqu.ai.agentx.team.WenquTeamGateway;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.hitl.HitlToolApprovalVo;
import com.wenqu.ai.vo.team.TeamDrainVo;
import com.wenqu.ai.vo.team.TeamEnabledVo;
import com.wenqu.ai.vo.team.TeamFeedVo;
import com.wenqu.ai.vo.team.TeamInterruptVo;
import com.wenqu.ai.vo.team.TeamInboxDropVo;
import com.wenqu.ai.vo.team.TeamInboxVo;
import com.wenqu.ai.vo.team.TeamMemberVo;
import com.wenqu.ai.vo.team.TeamMessageVo;
import com.wenqu.ai.vo.team.TeamPendingItemVo;
import com.wenqu.ai.vo.team.TeamPendingVo;
import com.wenqu.ai.vo.team.TeamSendVo;
import com.wenqu.ai.vo.team.TeamTaskEventVo;
import com.wenqu.ai.vo.team.TeamTasksVo;
import com.wenqu.ai.vo.team.TeamToggleVo;
import lombok.RequiredArgsConstructor;

/** 智能体团队：会话级开关、成员/消息/任务事件查询、发消息/中断/收起、成员回放与直播流。 */
@Service
@RequiredArgsConstructor
public class TeamWebService {
    private final AgentTeamService teamService;
    private final SessionService sessionService;
    private final WenquTeamGateway teamGateway;
    private final TeamTaskEventService taskEventService;
    private final TeamMemberLiveFeed liveFeed;
    private final HitlCardService hitlCards;
    private final TeamFeedService teamFeedService;
    private final TeamInboxLedger inboxLedger;

    public ResultJson<TeamEnabledVo> isEnabled(String sessionId) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(sessionId, uid);
        return ResultJson.ok(new TeamEnabledVo(sessionService.isTeamEnabled(sessionId),
                sessionService.isTeamChipVisible(sessionId)));
    }

    public ResultJson<TeamToggleVo> setEnabled(String sessionId, boolean enabled) {
        return setEnabled(RequestUser.uid(), sessionId, enabled);
    }

    /** 切换团队开关（身份由调用方带入）：面板按钮与 /team 命令共用同一套归属校验与写路径。 */
    public ResultJson<TeamToggleVo> setEnabled(String uid, String sessionId, boolean enabled) {
        sessionService.assertOwned(sessionId, uid);
        teamService.setEnabled(uid, sessionId, enabled);
        return ResultJson.ok(new TeamToggleVo(sessionId, enabled));
    }

    public ResultJson<List<TeamMemberVo>> members(String rootId) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(rootId, uid);
        return ResultJson.ok(teamService.listMembers(rootId, uid).stream().map(TeamWebService::memberVo).toList());
    }

    private static TeamMemberVo memberVo(AgentTeamService.Member m) {
        return new TeamMemberVo(m.sessionId(), m.name(), m.parentId(), m.rootId(), m.state(),
                m.agentId(), m.memberName(), m.agentName(), m.role());
    }

    public ResultJson<List<TeamMessageVo>> messages(String rootId, int limit) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(rootId, uid);
        return ResultJson.ok(teamGateway.messages(rootId, Math.min(Math.max(1, limit), 100)));
    }

    public ResultJson<TeamSendVo> send(String rootId, String member, String message) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(rootId, uid);
        Session target = sessionService.findTeamMember(rootId, member);
        if (target == null) {
            throw new BizException(404, "成员不存在：" + member);
        }
        String to = target.getMemberName() == null || target.getMemberName().isBlank()
                ? member : target.getMemberName();
        boolean ok = teamGateway.send(rootId, "lead", to, message);
        return ResultJson.ok(new TeamSendVo(ok));
    }

    public ResultJson<TeamInterruptVo> interrupt(String rootId, String memberSessionId) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(rootId, uid);
        requireMember(rootId, memberSessionId, uid);
        boolean ok = teamService.interruptMember(uid, rootId, memberSessionId);
        return ResultJson.ok(new TeamInterruptVo(ok));
    }

    public ResultJson<TeamDrainVo> drain(String rootId) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(rootId, uid);
        return ResultJson.ok(new TeamDrainVo(teamService.drain(uid, rootId)));
    }

    public ResultJson<List<Map<String, Object>>> memberHistory(String rootId, String memberId) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(rootId, uid);
        requireMember(rootId, memberId, uid);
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

    public ResultJson<TeamTasksVo> tasks(String rootId) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(rootId, uid);
        return ResultJson.ok(teamGateway.tasks(rootId));
    }

    public ResultJson<List<TeamTaskEventVo>> taskEvents(String rootId, String taskId) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(rootId, uid);
        return ResultJson.ok(taskEventService.list(rootId, taskId));
    }

    /** 团队动态时间轴：最近消息 + 任务事件按时间倒序合并（替代前端逐任务拉事件）。 */
    public ResultJson<TeamFeedVo> feed(String rootId, int limit) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(rootId, uid);
        return ResultJson.ok(teamFeedService.feed(rootId, limit));
    }

    /** 待确认聚合：根会话下所有成员当前挂起的工具审批卡。 */
    public ResultJson<TeamPendingVo> pending(String rootId) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(rootId, uid);
        List<TeamPendingItemVo> items = new ArrayList<>();
        for (AgentTeamService.Member m : teamService.listMembers(rootId, uid)) {
            for (HitlToolApprovalVo v : hitlCards.listPendingApprovals(m.sessionId(), uid)) {
                items.add(new TeamPendingItemVo(v.approvalId(), m.sessionId(), m.name(), v.tool(),
                        v.label(), v.hint(), v.args(), v.reason(), v.createdAt(), v.remainingMs(), v.live()));
            }
        }
        items.sort(Comparator.comparingLong(TeamPendingItemVo::createdAt).reversed());
        return ResultJson.ok(new TeamPendingVo(items));
    }


    /** 收件箱队列投影：QUEUED 全量 + 最近 APPLIED；可按目标成员会话过滤。 */
    public ResultJson<TeamInboxVo> inbox(String rootId, String memberSessionId, boolean includeApplied,
                                         int limit) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(rootId, uid);
        String member = memberSessionId == null || memberSessionId.isBlank() ? null : memberSessionId.trim();
        return ResultJson.ok(inboxLedger.queue(rootId, member, includeApplied, limit));
    }

    /** 取消一条仍在排队的收件箱项（CAS + 移出 Redis inbox；保留 DROPPED 审计行）。 */
    public ResultJson<TeamInboxDropVo> dropInbox(String rootId, String itemId) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(rootId, uid);
        return ResultJson.ok(new TeamInboxDropVo(inboxLedger.drop(rootId, itemId)));
    }

    private Session requireMember(String rootId, String memberId, String uid) {
        Session member = sessionService.sessionById(memberId);
        if (member == null || !SessionService.KIND_TEAM.equals(member.getKind())
                || !rootId.equals(member.getRootSessionId()) || !uid.equals(member.getUserId())) {
            throw new BizException(403, "该成员不属于此团队");
        }
        return member;
    }
}
