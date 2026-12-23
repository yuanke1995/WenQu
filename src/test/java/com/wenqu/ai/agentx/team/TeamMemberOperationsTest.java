package com.wenqu.ai.agentx.team;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.service.agents.AgentService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.user.UserIdentityService;
import io.agentscope.harness.agent.filesystem.remote.store.StoreItem;
import io.agentscope.harness.agent.team.TeamClient;

/**
 * 团队成员 spawn 的智能体解析硬闸：显式 agent_ref 必须在 lead 的委派清单里（或就是 lead 自己），
 * 清单为空（默认不派遣）时编一个 id 建成员会被拒；未指定 agent_ref 仍回落 lead/默认智能体。
 */
class TeamMemberOperationsTest {

    private WenquMysqlBaseStore store;
    private SessionService sessionService;
    private AgentService agentService;
    private TeamDelivery teamDelivery;
    private UserIdentityService userIdentityService;
    private TeamLeadResolver leadResolver;
    private TeamClient client;
    private TeamMemberOperations ops;

    @BeforeEach
    void setUp() {
        store = mock(WenquMysqlBaseStore.class);
        sessionService = mock(SessionService.class);
        agentService = mock(AgentService.class);
        teamDelivery = mock(TeamDelivery.class);
        userIdentityService = mock(UserIdentityService.class);
        leadResolver = mock(TeamLeadResolver.class);
        client = mock(TeamClient.class);
        ops = new TeamMemberOperations(store, sessionService, agentService,
                teamDelivery, userIdentityService, client, leadResolver);
        doAnswer(inv -> {
            ((Runnable) inv.getArgument(1)).run();
            return null;
        }).when(userIdentityService).asUser(eq("u1"), any(Runnable.class));
    }

    private static Agent agent(String id, String name) {
        Agent a = new Agent();
        a.setId(id);
        a.setName(name);
        return a;
    }

    private Session root(String agentId) {
        Session s = new Session();
        s.setId("root-1");
        s.setUserId("u1");
        s.setAgentId(agentId);
        when(sessionService.sessionById("root-1")).thenReturn(s);
        when(sessionService.findTeamMember("root-1", "reviewer")).thenReturn(null);
        when(sessionService.createTeamSession(eq("u1"), eq("root-1"), eq("root-1"),
                eq("reviewer"), anyString())).thenReturn("child-1");
        return s;
    }

    @Test
    @DisplayName("显式 agent_ref 在 lead 委派清单内 → 正常建成员")
    void explicitRefInListSpawns() {
        Agent lead = agent("lead-a", "主助手");
        Agent sub = agent("sub-a", "智报助手");
        root("lead-a");
        when(agentService.resolveForTurn("lead-a", null)).thenReturn(lead);
        when(agentService.resolveForTurn("sub-a", null)).thenReturn(sub);
        when(agentService.consultCandidates("lead-a")).thenReturn(List.of(sub));

        ops.spawnMemberSession("root-1", "reviewer", "sub-a");

        verify(sessionService).createTeamSession("u1", "root-1", "root-1", "reviewer", "sub-a");
    }

    @Test
    @DisplayName("显式 agent_ref 就是 lead 自己 → 放行（提示词允许拿不准用根助手 id）")
    void explicitRefSelfAllowed() {
        Agent lead = agent("lead-a", "主助手");
        root("lead-a");
        when(agentService.resolveForTurn("lead-a", null)).thenReturn(lead);
        when(agentService.consultCandidates("lead-a")).thenReturn(List.of());

        ops.spawnMemberSession("root-1", "reviewer", "lead-a");

        verify(sessionService).createTeamSession("u1", "root-1", "root-1", "reviewer", "lead-a");
    }

    @Test
    @DisplayName("显式 agent_ref 不在 lead 清单（空清单默认不派遣）→ 403 不建成员")
    void explicitRefOutsideListRejected() {
        Agent lead = agent("lead-a", "主助手");
        Agent stranger = agent("stranger", "野助手");
        root("lead-a");
        when(agentService.resolveForTurn("lead-a", null)).thenReturn(lead);
        when(agentService.resolveForTurn("stranger", null)).thenReturn(stranger);
        when(agentService.consultCandidates("lead-a")).thenReturn(List.of());

        assertThatThrownBy(() -> ops.spawnMemberSession("root-1", "reviewer", "stranger"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("未列入当前根智能体的委派清单");
        verify(sessionService, never()).createTeamSession(anyString(), anyString(), anyString(),
                anyString(), anyString());
    }

    @Test
    @DisplayName("未指定 agent_ref → 回落 lead 自己，不受清单限制")
    void unspecifiedRefFallsBackToLead() {
        Agent lead = agent("lead-a", "主助手");
        root("lead-a");
        when(agentService.resolveForTurn("lead-a", null)).thenReturn(lead);
        when(agentService.consultCandidates("lead-a")).thenReturn(List.of());

        ops.spawnMemberSession("root-1", "reviewer", null);

        verify(sessionService).createTeamSession("u1", "root-1", "root-1", "reviewer", "lead-a");
    }

    @Test
    @DisplayName("spawn 前任务已指派给成员 → 建好后投一条收件箱 kickoff，避免成员停在 IDLE")
    void assignedBeforeSpawnWakesMember() {
        Agent lead = agent("lead-a", "主助手");
        Agent sub = agent("sub-a", "智报助手");
        root("lead-a");
        when(agentService.resolveForTurn("lead-a", null)).thenReturn(lead);
        when(agentService.resolveForTurn("sub-a", null)).thenReturn(sub);
        when(agentService.consultCandidates("lead-a")).thenReturn(List.of(sub));
        when(store.search(eq(List.of("teams", "default", "root-1", "tasks")), eq(100), eq(0)))
                .thenReturn(List.of(new StoreItem("task-1",
                        Map.of("owner", "reviewer", "state", "pending"), 1L)));

        ops.spawnMemberSession("root-1", "reviewer", "sub-a");

        verify(teamDelivery).deliverSpawnKickoff(eq("u1"), eq("root-1"), eq("child-1"), eq("reviewer"), anyString());
    }

    @Test
    @DisplayName("spawn 时名下任务仍被阻塞 → 不叫醒，留在 IDLE")
    void blockedTaskDoesNotWakeMember() {
        Agent lead = agent("lead-a", "主助手");
        Agent sub = agent("sub-a", "智报助手");
        root("lead-a");
        when(agentService.resolveForTurn("lead-a", null)).thenReturn(lead);
        when(agentService.resolveForTurn("sub-a", null)).thenReturn(sub);
        when(agentService.consultCandidates("lead-a")).thenReturn(List.of(sub));
        when(store.search(eq(List.of("teams", "default", "root-1", "tasks")), eq(100), eq(0)))
                .thenReturn(List.of(
                        new StoreItem("task-1", Map.of("taskId", "task-1", "state", "pending",
                                "owner", "other", "blockedBy", List.of()), 1L),
                        new StoreItem("task-2", Map.of("taskId", "task-2", "state", "pending",
                                "owner", "reviewer", "blockedBy", List.of("task-1")), 2L)));

        ops.spawnMemberSession("root-1", "reviewer", "sub-a");

        verify(teamDelivery, never()).deliverSpawnKickoff(anyString(), anyString(), anyString(),
                anyString(), anyString());
    }

    @Test
    @DisplayName("lead 身份从持久化 meta 解析：会话行无 agent_id 也能按 meta.leadRef 校验委派清单")
    void leadIdentityResolvedFromPersistedMeta() {
        Agent lead = agent("lead-a", "主助手");
        Agent stranger = agent("stranger", "野助手");
        Session s = new Session();
        s.setId("root-1");
        s.setUserId("u1");
        s.setAgentId(null);
        when(sessionService.sessionById("root-1")).thenReturn(s);
        when(sessionService.findTeamMember("root-1", "reviewer")).thenReturn(null);
        when(sessionService.createTeamSession(eq("u1"), eq("root-1"), eq("root-1"),
                eq("reviewer"), anyString())).thenReturn("child-1");
        when(leadResolver.resolve("u1", "root-1")).thenReturn("lead-a");
        when(agentService.resolveForTurn("lead-a", null)).thenReturn(lead);
        when(agentService.resolveForTurn("stranger", null)).thenReturn(stranger);
        when(agentService.consultCandidates("lead-a")).thenReturn(List.of());

        assertThatThrownBy(() -> ops.spawnMemberSession("root-1", "reviewer", "stranger"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("未列入当前根智能体的委派清单");
    }

    @Test
    @DisplayName("任务数超过一页时仍能分页找到成员的可认领任务并投递 kickoff")
    void claimableTaskBeyondFirstPageWakesMember() {
        Agent lead = agent("lead-a", "主助手");
        root("lead-a");
        when(agentService.resolveForTurn("lead-a", null)).thenReturn(lead);
        when(agentService.consultCandidates("lead-a")).thenReturn(List.of());
        List<StoreItem> page1 = new java.util.ArrayList<>();
        for (int i = 0; i < 100; i++) {
            page1.add(new StoreItem("task-" + i,
                    Map.of("taskId", "task-" + i, "owner", "other", "state", "completed"), 1L));
        }
        when(store.search(eq(List.of("teams", "default", "root-1", "tasks")), eq(100), eq(0)))
                .thenReturn(page1);
        when(store.search(eq(List.of("teams", "default", "root-1", "tasks")), eq(100), eq(100)))
                .thenReturn(List.of(new StoreItem("task-200",
                        Map.of("taskId", "task-200", "owner", "reviewer", "state", "pending",
                                "blockedBy", List.of()), 1L)));

        ops.spawnMemberSession("root-1", "reviewer", null);

        verify(teamDelivery).deliverSpawnKickoff(eq("u1"), eq("root-1"), eq("child-1"), eq("reviewer"), anyString());
    }
}
