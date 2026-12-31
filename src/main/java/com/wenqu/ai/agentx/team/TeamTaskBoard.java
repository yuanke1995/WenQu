package com.wenqu.ai.agentx.team;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.agent.team.TeamTaskEventService;
import com.wenqu.ai.run.RunLiveEventPublisher;
import com.wenqu.ai.service.chat.SessionLiveHub;
import com.wenqu.ai.vo.team.TeamTaskEdgeVo;
import com.wenqu.ai.vo.team.TeamTaskVo;
import com.wenqu.ai.vo.team.TeamTasksVo;
import io.agentscope.harness.agent.team.TeamClient;
import io.agentscope.harness.agent.team.TeamTask;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 框架团队门面的任务板侧操作：任务图 DTO、依赖 CAS 追加与成环检测。
 *
 * <p>从 {@link WenquTeamGateway} 拆出，行为与返回文案不变。
 */
@Slf4j
@RequiredArgsConstructor
class TeamTaskBoard {

    private final WenquMysqlBaseStore store;
    private final TeamClient client;
    private final TeamTaskEventService taskEvents;
    private final RunLiveEventPublisher chatRunBus;
    private final SessionLiveHub sessionLiveHub;

    /** 任务图 DTO（{nodes,edges}，形状对齐原 TeamTaskService.graph，前端 TeamPanel 无需改）。 */
    TeamTasksVo tasks(String rootSessionId) {
        List<TeamTask> tasks;
        try {
            tasks = client.listTasks(WenquTeamGateway.namespace(), WenquTeamGateway.teamName(rootSessionId)).block();
        } catch (RuntimeException e) {
            tasks = List.of();
        }
        if (tasks == null){ tasks = List.of(); }
        Map<String, TeamTask> byId = new HashMap<>();
        Set<String> completed = new HashSet<>();
        for (TeamTask t : tasks) {
            byId.put(t.taskId(), t);
            if (TeamTask.COMPLETED.equals(t.state())){ completed.add(t.taskId()); }
        }
        List<TeamTaskVo> nodes = new ArrayList<>();
        List<TeamTaskEdgeVo> edges = new ArrayList<>();
        for (TeamTask t : tasks) {
            int blocked = 0;
            for (String b : t.blockedBy() == null ? List.<String>of() : t.blockedBy()) {
                edges.add(new TeamTaskEdgeVo(b, t.taskId()));
                if (!completed.contains(b)){ blocked++; }
            }
            String state;
            if (TeamTask.PENDING.equals(t.state()) && blocked == 0) {
                state = "READY";
            } else if (TeamTask.PENDING.equals(t.state())) {
                state = "PENDING";
            } else {
                state = t.state() == null ? "PENDING" : t.state().toUpperCase();
            }
            nodes.add(new TeamTaskVo(t.taskId(), t.subject(), t.description(), state,
                    t.owner(), blocked, t.result()));
        }
        return new TeamTasksVo(nodes, edges);
    }

    /**
     * 给两个任务加一条依赖（from 完成后 to 才可认领）。
     * <p>框架 {@code TeamTool.createTask} 不暴露 {@code blockedBy}、{@code TeamClient} 也没有独立的
     * addDependency，所以这里在框架的 BaseStore 任务条目上做一次 CAS 追加——只是暴露框架数据模型的
     * 一个缺口，不是另造一套任务板。返回 null=成功，否则错误文本。
     */
    String addDependency(String rootSessionId, String fromRef, String toRef) {
        String fromId = resolveTaskId(rootSessionId, fromRef);
        if (fromId == null){ return "找不到前置任务「" + fromRef + "」"; }
        String toId = resolveTaskId(rootSessionId, toRef);
        if (toId == null){ return "找不到后继任务「" + toRef + "」"; }
        if (fromId.equals(toId)){ return "不能给自己加依赖"; }
        return appendDependency(rootSessionId, fromId, toId);
    }

    private String appendDependency(String rootSessionId, String fromId, String toId) {
        List<TeamTask> tasks;
        try {
            tasks = client.listTasks(WenquTeamGateway.namespace(), WenquTeamGateway.teamName(rootSessionId)).block();
        } catch (RuntimeException e) {
            return "读取任务板失败：" + e.getMessage();
        }
        if (tasks == null){ return "读取任务板失败"; }
        Map<String, TeamTask> byId = indexTasks(tasks);
        TeamTask from = byId.get(fromId);
        TeamTask to = byId.get(toId);
        if (from == null || to == null){ return "任务不存在或不属于本团队"; }
        if (to.blockedBy() != null && to.blockedBy().contains(fromId)){ return "依赖已存在"; }
        // 成环检测：from 若已（传递地）依赖 to，再加 to→from 就成环
        if (dependsTransitively(byId, fromId, toId)){ return "依赖会成环"; }
        return persistDependency(rootSessionId, from, to, fromId);
    }

    private String persistDependency(String rootSessionId, TeamTask from, TeamTask to, String fromId) {
        List<String> blocked = new ArrayList<>(to.blockedBy() == null ? List.of() : to.blockedBy());
        blocked.add(fromId);
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("taskId", to.taskId());
        value.put("teamName", to.teamName());
        value.put("namespace", to.namespace());
        value.put("subject", to.subject());
        value.put("description", to.description());
        value.put("state", to.state());
        value.put("owner", to.owner());
        value.put("blockedBy", blocked);
        value.put("result", to.result());
        value.put("version", to.version() + 1);
        boolean ok = store.putIfVersion(
                List.of("teams", WenquTeamGateway.namespace(), WenquTeamGateway.teamName(rootSessionId), "tasks"),
                to.taskId(), value, to.version());
        if (!ok){ return "任务刚被改动，请重试"; }
        // 时间线 + 实时：创建/认领/完成等由 WenquTeamClient 旁听，唯独「依赖」这个 shim 自己补
        try {
            taskEvents.record(rootSessionId, to.taskId(), "depended",
                    "前置：" + from.subject() + " → 后继：" + to.subject());
            Map<String, Object> frame = new LinkedHashMap<>();
            frame.put("taskId", to.taskId());
            frame.put("subject", to.subject());
            frame.put("state", to.state());
            frame.put("owner", to.owner());
            chatRunBus.publishToSession(rootSessionId, "team_task", JSON.toJSONString(frame));
            sessionLiveHub.publish(rootSessionId, "team_task", JSON.toJSONString(frame));
        } catch (Exception ignored) {
            // 时间线/实时失败不影响依赖本身
        }
        return null;
    }

    private static Map<String, TeamTask> indexTasks(List<TeamTask> tasks) {
        Map<String, TeamTask> byId = new HashMap<>();
        for (TeamTask t : tasks){ byId.put(t.taskId(), t); }
        return byId;
    }

    /** from 顺着 blockedBy 能否走到 target（用于成环判定）。 */
    private static boolean dependsTransitively(Map<String, TeamTask> byId, String from, String target) {
        java.util.Deque<String> stack = new java.util.ArrayDeque<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        stack.push(from);
        int guard = 0;
        while (!stack.isEmpty() && guard++ < 1000) {
            String cur = stack.pop();
            if (!seen.add(cur)){ continue; }
            if (cur.equals(target)){ return true; }
            TeamTask t = byId.get(cur);
            if (t == null || t.blockedBy() == null){ continue; }
            for (String b : t.blockedBy()){ stack.push(b); }
        }
        return false;
    }

    /** 任务标题或 id → 任务 id（同板内标题唯一）。 */
    private String resolveTaskId(String rootSessionId, String ref) {
        if (ref == null || ref.isBlank()){ return null; }
        String r = ref.trim();
        try {
            List<TeamTask> tasks = client.listTasks(WenquTeamGateway.namespace(),
                    WenquTeamGateway.teamName(rootSessionId)).block();
            if (tasks == null){ return null; }
            for (TeamTask t : tasks) {
                if (r.equals(t.taskId())){
                    return t.taskId();
                }
            }
            for (TeamTask t : tasks) {
                if (r.equals(t.subject())){
                    return t.taskId();
                }
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }
}
