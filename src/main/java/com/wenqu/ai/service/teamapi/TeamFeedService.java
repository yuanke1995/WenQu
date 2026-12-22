package com.wenqu.ai.service.teamapi;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import com.wenqu.ai.agent.team.TeamTaskEventService;
import com.wenqu.ai.agentx.team.WenquTeamGateway;
import com.wenqu.ai.vo.team.TeamFeedItemVo;
import com.wenqu.ai.vo.team.TeamFeedVo;
import com.wenqu.ai.vo.team.TeamMessageVo;
import com.wenqu.ai.vo.team.TeamTaskVo;
import lombok.RequiredArgsConstructor;

/**
 * 团队动态读模型：把框架邮箱里的最近消息与任务事件账本合并成一条按时间倒序的时间轴。
 * 只读，不写任何团队状态。
 */
@Service
@RequiredArgsConstructor
public class TeamFeedService {

    private final WenquTeamGateway teamGateway;
    private final TeamTaskEventService taskEventService;

    /** 合并最近消息与任务事件，取最近 limit 条（时间倒序）。 */
    public TeamFeedVo feed(String rootId, int limit) {
        int cap = Math.min(Math.max(1, limit), 100);
        List<TeamFeedItemVo> items = new ArrayList<>();
        collectMessages(rootId, cap, items);
        collectTaskEvents(rootId, cap, items);
        items.sort(Comparator.comparing(TeamFeedItemVo::at, Comparator.nullsLast(String::compareTo)).reversed());
        if (items.size() > cap) {
            return new TeamFeedVo(new ArrayList<>(items.subList(0, cap)));
        }
        return new TeamFeedVo(items);
    }

    private void collectMessages(String rootId, int cap, List<TeamFeedItemVo> out) {
        for (TeamMessageVo m : teamGateway.messages(rootId, cap)) {
            out.add(new TeamFeedItemVo("message", m.at() == null ? "" : m.at(),
                    m.from(), m.to(), m.text(), null, null, null, null));
        }
    }

    private void collectTaskEvents(String rootId, int cap, List<TeamFeedItemVo> out) {
        Map<String, String> subjectOf = new HashMap<>();
        try {
            for (TeamTaskVo n : teamGateway.tasks(rootId).nodes()) {
                subjectOf.put(n.id(), n.subject());
            }
        } catch (RuntimeException ignored) {
            // 任务板读失败时事件仍可展示（标题退化成任务 ID）
        }
        for (TeamTaskEventService.EventRow e : taskEventService.listByRoot(rootId, cap)) {
            out.add(new TeamFeedItemVo("task", e.at() == null ? "" : e.at(),
                    null, null, null, e.taskId(), subjectOf.get(e.taskId()), e.kind(), e.detail()));
        }
    }
}
