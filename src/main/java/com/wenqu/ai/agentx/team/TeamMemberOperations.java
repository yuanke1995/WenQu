package com.wenqu.ai.agentx.team;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.service.agents.AgentService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.user.UserIdentityService;
import io.agentscope.harness.agent.filesystem.remote.store.StoreItem;
import io.agentscope.harness.agent.team.TeamClient;
import io.agentscope.harness.agent.team.TeamConflictException;
import io.agentscope.harness.agent.team.TeamContext;
import io.agentscope.harness.agent.team.TeamCreateSpec;
import io.agentscope.harness.agent.team.TeamMemberInfo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 框架团队门面的成员侧操作：建团队 / 名册 / 成员会话生命周期 / TeamContext。
 *
 * <p>从 {@link WenquTeamGateway} 拆出，行为与日志口径不变。
 */
@Slf4j
@RequiredArgsConstructor
class TeamMemberOperations {

    /** 框架 TeamTool 支持的动作（spawn/shutdown 由本网关接到问渠成员生命周期；submitPlan 等仍不支持）。 */
    private static final List<String> LEAD_ACTIONS = List.of(
            "listTasks", "createTask", "assignTask", "claimTask", "unclaimTask",
            "completeTask", "failTask", "listClaimableTasks",
            "sendMessage", "broadcastMessage", "listMessages", "listMembers",
            "spawnMember", "shutdownMember", "completeTeam");

    private static final List<String> WORKER_ACTIONS = List.of(
            "listTasks", "listClaimableTasks", "claimTask", "unclaimTask",
            "completeTask", "failTask",
            "sendMessage", "broadcastMessage", "listMessages", "listMembers");

    private final WenquMysqlBaseStore store;
    private final SessionService sessionService;
    private final AgentService agentService;
    private final TeamWakeService teamWakeService;
    private final UserIdentityService userIdentityService;
    private final TeamClient client;
    /** 团队 lead 身份的唯一持久源（框架 meta.leadRef），不再用进程内缓存。 */
    private final TeamLeadResolver leadResolver;

    /** 确保团队存在并把 lead 名册种下。幂等：已存在吞掉冲突。 */
    void ensureTeam(String rootSessionId, String leadAgentRef) {
        if (rootSessionId == null || rootSessionId.isBlank()){ return; }
        try {
            client.createTeam(new TeamCreateSpec(WenquTeamGateway.teamName(rootSessionId),
                    WenquTeamGateway.namespace(),
                    "团队会话 " + rootSessionId, leadAgentRef == null ? "" : leadAgentRef, "",
                    List.of())).block();
        } catch (TeamConflictException exists) {
            // 已建过：名册已存在，直接返回
        } catch (RuntimeException e) {
            log.warn("[TEAM] ensureTeam 失败 root={}: {}", rootSessionId, e.toString());
        }
    }

    /** 成员创建后补一条名册（框架 TeamClient 没有 addMember，直写 BaseStore 的成员命名空间）。 */
    void addMember(String rootSessionId, String memberName, String agentRef, String sessionId) {
        if (rootSessionId == null || memberName == null || memberName.isBlank()){ return; }
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("memberName", memberName);
        value.put("agentRef", agentRef == null ? "" : agentRef);
        value.put("phase", "Working");
        value.put("sessionId", sessionId == null ? "" : sessionId);
        value.put("deployMode", "byo");
        value.put("isLead", WenquTeamGateway.LEAD.equals(memberName));
        store.put(List.of("teams", WenquTeamGateway.namespace(), WenquTeamGateway.teamName(rootSessionId),
                "members"), memberName, value);
    }

    /**
     * 框架 {@code team(action=spawnMember)} 的落点：建一条问渠 {@code kind=team} 持久成员会话，并补进框架名册。
     * <p>这是「control-plane」该做的事——{@code LocalTeamClient.spawnMember} 只是抛
     * “requires control-plane TeamClient”。{@code agentRef} 必须是当前根用户可读的真实智能体 id：
     * 解析失败 fail-loud 回给 lead，不再静默回落成「无 agent 成员」；未指定时才用根会话/平台默认智能体。
     */
    void spawnMemberSession(String rootSessionId, String memberName, String agentRef) {
        if (rootSessionId == null || rootSessionId.isBlank() || memberName == null || memberName.isBlank()) {
            throw new com.wenqu.ai.common.BizException(400, "团队成员名或根会话为空，未创建成员");
        }
        Session root = sessionService.sessionById(rootSessionId);
        if (root == null) {
            throw new com.wenqu.ai.common.BizException(404, "根会话不存在，未创建团队成员");
        }
        String uid = root.getUserId();
        if (uid == null || uid.isBlank()) {
            throw new com.wenqu.ai.common.BizException(409, "根会话没有归属用户，未创建团队成员");
        }
        // 框架团队工具跑在它自己的线程上：不重放身份，agentService.resolveForTurn 会把用户自己的智能体
        // 判成不可读，成员就静默变成「无 agent」——随后落到平台默认档，MCP 等需要确认的能力全部不可用。
        String[] spawned = new String[2];
        userIdentityService.asUser(uid, () -> {
            String agentId = resolveMemberAgent(root, agentRef);
            // 成员名是团队内唯一可寻址的身份：已存在就复用/修正，不再新建一条同名会话
            Session existing = sessionService.findTeamMember(rootSessionId, memberName);
            if (existing != null) {
                reuseOrRejectExisting(rootSessionId, memberName, existing, agentId);
                return;
            }
            String child = sessionService.createTeamSession(uid, rootSessionId, rootSessionId,
                    memberName, agentId);
            // 刚建出来还没跑：置 IDLE 等 lead 发消息唤醒（createTeamSession 默认 RUNNING 只适用于首轮即跑的分支）
            sessionService.updateMemberState(child, "IDLE");
            addMember(rootSessionId, memberName, agentId, child);
            spawned[0] = child;
            spawned[1] = agentId;
            log.info("[TEAM] spawnMember root={} member={} agent={} session={}",
                    rootSessionId, memberName, agentId, child);
        });
        // lead 若在 spawn 之前就 assignTask（自然顺序：建板 → 指派 → 派人），唤醒会因成员尚未创建而落空；
        // 成员建好后这里补叫一轮。只在它名下的任务当下真的可认领时才叫醒：被前置阻塞的成员先留在 IDLE，
        // 等 lead 收到上游完成通知后再叫起，避免一建出来就去认领阻塞任务刷一串 conflict。
        if (spawned[0] != null && hasClaimableTask(rootSessionId, memberName)) {
            teamWakeService.wake(uid, spawned[0], spawned[1],
                    "你已被加入团队，任务板已有可认领的任务，请查看任务板并认领执行。");
        }
    }

    /** 任务板每页大小；分页扫完全部任务，避免任务数超过首页时误判成员没有可认领任务。 */
    private static final int TASK_SCAN_PAGE = 100;

    private List<StoreItem> allTasks(String rootSessionId) {
        List<String> ns = List.of("teams", WenquTeamGateway.namespace(),
                WenquTeamGateway.teamName(rootSessionId), "tasks");
        List<StoreItem> all = new ArrayList<>();
        for (int offset = 0; ; offset += TASK_SCAN_PAGE) {
            List<StoreItem> page = store.search(ns, TASK_SCAN_PAGE, offset);
            if (page == null || page.isEmpty()){ break; }
            all.addAll(page);
            if (page.size() < TASK_SCAN_PAGE){ break; }
        }
        return all;
    }

    private boolean hasClaimableTask(String rootSessionId, String memberName) {
        try {
            List<StoreItem> tasks = allTasks(rootSessionId);
            java.util.Set<String> completed = new java.util.HashSet<>();
            for (StoreItem item : tasks) {
                if ("completed".equals(item.value().get("state"))) {
                    completed.add(String.valueOf(item.value().get("taskId")));
                }
            }
            for (StoreItem item : tasks) {
                Map<String, Object> v = item.value();
                if (!memberName.equals(v.get("owner"))){ continue; }
                Object state = v.get("state");
                if (!"pending".equals(state) && !"ready".equals(state)){ continue; }
                Object blockedBy = v.get("blockedBy");
                boolean blocked = false;
                if (blockedBy instanceof List<?> list) {
                    for (Object dep : list) {
                        if (!completed.contains(String.valueOf(dep))) {
                            blocked = true;
                            break;
                        }
                    }
                }
                if (!blocked){ return true; }
            }
        } catch (Exception e) {
            log.warn("[TEAM] 读取成员任务失败 root={} member={}: {}", rootSessionId, memberName, e.toString());
        }
        return false;
    }

    private void reuseOrRejectExisting(String rootSessionId, String memberName, Session existing, String agentId) {
        String bound = existing.getAgentId();
        if (bound == null || bound.isBlank()) {
            sessionService.updateMemberAgent(existing.getId(), agentId);
            addMember(rootSessionId, memberName, agentId, existing.getId());
            log.info("[TEAM] spawnMember 复用并修正既有成员 root={} member={} agent={} session={}",
                    rootSessionId, memberName, agentId, existing.getId());
            return;
        }
        throw new com.wenqu.ai.common.BizException(409,
                "团队成员「" + memberName + "」已存在；要换人请先 shutdownMember 再重新派");
    }

    /**
     * 解析成员智能体：显式 agentRef 必须真实可读，且落在 lead 自己的委派清单里（或就是 lead 自己——
     * 提示词允许「拿不准就用当前根助手自己的 id」）；不在清单里 fail-loud 回给 lead 一句能改的话。
     * 未指定时才用 lead 自己，再退到平台默认智能体（不受清单限制——这不是委派某位指定助手）。
     */
    private String resolveMemberAgent(Session root, String agentRef) {
        if (agentRef != null && !agentRef.isBlank()) {
            Agent a = agentService.resolveForTurn(agentRef.trim(), null);
            if (a == null) {
                throw new BizException(404,
                        "agent_ref「" + agentRef + "」不存在、已停用或当前用户无权使用；未创建团队成员");
            }
            String leadId = leadAgentId(root);
            boolean self = leadId != null && leadId.equals(a.getId());
            boolean delegated = leadId != null && agentService.consultCandidates(leadId).stream()
                    .anyMatch(x -> x.getId().equals(a.getId()));
            if (!self && !delegated) {
                throw new BizException(403,
                        "agent_ref「" + agentRef + "」未列入当前根智能体的委派清单；未创建团队成员");
            }
            return a.getId();
        }
        String leadId = leadAgentId(root);
        if (leadId != null){ return leadId; }
        throw new BizException(409,
                "根会话没有可用的智能体，且平台没有默认智能体；未创建团队成员");
    }

    /** 根会话当前 lead 身份：团队持久化 meta.leadRef → 会话行 → 平台默认智能体（跨重启/换副本可恢复）。 */
    private String leadAgentId(Session root) {
        String candidate = leadResolver == null ? null : leadResolver.resolve(root.getUserId(), root.getId());
        if (candidate == null || candidate.isBlank()){ candidate = root.getAgentId(); }
        if (candidate != null && !candidate.isBlank()) {
            Agent a = agentService.resolveForTurn(candidate, null);
            if (a != null){ return a.getId(); }
        }
        Agent def = agentService.defaultAgent();
        if (def != null && def.getId() != null && !def.getId().isBlank()){ return def.getId(); }
        return null;
    }

    /** 框架 {@code team(action=shutdownMember)}：把成员标 STOPPED（会话与历史保留，可再唤醒）。 */
    void shutdownMemberSession(String rootSessionId, String memberName) {
        Session m = sessionService.findTeamMember(rootSessionId, memberName);
        if (m != null){ sessionService.updateMemberState(m.getId(), "STOPPED"); }
    }

    /**
     * 主动叫起某成员一轮。框架 {@code TeamWakeups} 只认「已实例化的 TeamsMiddleware」，
     * 刚 spawn 还没跑过的成员拿不到 hook；这里用宿主 {@link TeamWakeService} 直接把收件箱那一轮跑起来。
     */
    void wakeMember(String rootSessionId, String memberName, String message) {
        if (teamWakeService == null || rootSessionId == null || memberName == null){ return; }
        Session m = sessionService.findTeamMember(rootSessionId, memberName);
        if (m == null){ return; }
        Session root = sessionService.sessionById(rootSessionId);
        String uid = root == null ? m.getUserId() : root.getUserId();
        try {
            teamWakeService.wake(uid, m.getId(), m.getAgentId(), message);
        } catch (Exception e) {
            log.warn("[TEAM] 唤醒成员失败 root={} member={}: {}", rootSessionId, memberName, e.toString());
        }
    }

    /** 构造某会话的 TeamContext（根=lead，成员=worker）。 */
    TeamContext contextFor(String rootSessionId, String myRole, boolean isLead) {
        List<TeamContext.MemberSnapshot> snaps = new ArrayList<>();
        try {
            for (TeamMemberInfo m : client.listMembers(WenquTeamGateway.namespace(),
                    WenquTeamGateway.teamName(rootSessionId)).block()) {
                snaps.add(new TeamContext.MemberSnapshot(m.memberName(), m.agentRef(), m.phase()));
            }
        } catch (RuntimeException e) {
            log.debug("[TEAM] 读名册失败 root={}: {}", rootSessionId, e.toString());
        }
        return new TeamContext(WenquTeamGateway.teamName(rootSessionId), WenquTeamGateway.namespace(),
                "团队会话 " + rootSessionId,
                myRole == null ? WORKER_ACTIONS.get(0) : myRole, isLead, snaps,
                isLead ? LEAD_ACTIONS : WORKER_ACTIONS);
    }

    /** 成员名册（供控制器/面板）：名字、会话 id、状态、agent 名。 */
    List<Map<String, Object>> members(String rootSessionId) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            for (TeamMemberInfo m : client.listMembers(WenquTeamGateway.namespace(),
                    WenquTeamGateway.teamName(rootSessionId)).block()) {
                Map<String, Object> one = new LinkedHashMap<>();
                one.put("name", m.memberName());
                one.put("sessionId", m.sessionId());
                one.put("agentId", m.agentRef());
                one.put("state", m.phase());
                one.put("isLead", m.isLead());
                out.add(one);
            }
        } catch (RuntimeException e) {
            log.debug("[TEAM] 读名册失败 root={}: {}", rootSessionId, e.toString());
        }
        return out;
    }
}
