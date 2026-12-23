package com.wenqu.ai.agentx.team;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.service.session.SessionService;

/** 团队投递接线：框架唤醒桥统一解析目标会话 → 账本入队 → 通知调度器；按模板归类展示用 kind。 */
class TeamDeliveryTest {

    private TeamInboxLedger ledger;
    private TeamWakeCoordinator coordinator;
    private SessionService sessionService;
    private TeamDelivery delivery;

    @BeforeEach
    void setUp() {
        ledger = mock(TeamInboxLedger.class);
        coordinator = mock(TeamWakeCoordinator.class);
        sessionService = mock(SessionService.class);
        delivery = new TeamDelivery(ledger, coordinator, sessionService);
    }

    private static Session session(String id, String userId, String kind) {
        Session s = new Session();
        s.setId(id);
        s.setUserId(userId);
        s.setKind(kind);
        return s;
    }

    @Test
    @DisplayName("成员消息：解析到成员会话，入账 QUEUED 并通知调度器")
    void memberMessageGoesToInbox() {
        when(sessionService.findTeamMember("root-1", "a"))
                .thenReturn(session("child-1", "u1", SessionService.KIND_TEAM));

        assertThat(delivery.onTeamWakeup("root-1", "a", "请认领 task-1，计算 1+1")).isTrue();

        ArgumentCaptor<TeamInboxLedger.Delivery> cap = ArgumentCaptor.forClass(TeamInboxLedger.Delivery.class);
        verify(ledger).deliver(cap.capture());
        assertThat(cap.getValue().rootSessionId()).isEqualTo("root-1");
        assertThat(cap.getValue().targetSessionId()).isEqualTo("child-1");
        assertThat(cap.getValue().memberName()).isEqualTo("a");
        assertThat(cap.getValue().kind()).isEqualTo("MESSAGE");
        assertThat(cap.getValue().text()).isEqualTo("请认领 task-1，计算 1+1");
        verify(coordinator).onDeliver("u1", "child-1");
    }

    @Test
    @DisplayName("lead 目标：解析到根会话；任务完成通知归类 TASK_SETTLED 并带成员发送者")
    void leadTargetClassifiesSettled() {
        when(sessionService.sessionById("root-1")).thenReturn(session("root-1", "u1", "chat"));
        String text = "[team] Task task-1 (计算 1+1) completed by a.\n\nResult:\n1+1=2";

        assertThat(delivery.onTeamWakeup("root-1", "lead", text)).isTrue();

        ArgumentCaptor<TeamInboxLedger.Delivery> cap = ArgumentCaptor.forClass(TeamInboxLedger.Delivery.class);
        verify(ledger).deliver(cap.capture());
        assertThat(cap.getValue().targetSessionId()).isEqualTo("root-1");
        assertThat(cap.getValue().kind()).isEqualTo("TASK_SETTLED");
        assertThat(cap.getValue().sender()).isEqualTo("a");
        verify(coordinator).onDeliver("u1", "root-1");
    }

    @Test
    @DisplayName("目标会话不存在（成员尚未 spawn）→ 返回 false，不投递")
    void missingTargetSkipsDelivery() {
        when(sessionService.findTeamMember("root-1", "ghost")).thenReturn(null);

        assertThat(delivery.onTeamWakeup("root-1", "ghost", "hi")).isFalse();

        verify(ledger, never()).deliver(any());
        verify(coordinator, never()).onDeliver(any(), any());
    }

    @Test
    @DisplayName("spawn kickoff：单次幂等键投递并通知调度器")
    void spawnKickoffUsesDedupKey() {
        delivery.deliverSpawnKickoff("u1", "root-1", "child-1", "a", "你已被加入团队");

        ArgumentCaptor<TeamInboxLedger.Delivery> cap = ArgumentCaptor.forClass(TeamInboxLedger.Delivery.class);
        verify(ledger).deliver(cap.capture());
        assertThat(cap.getValue().kind()).isEqualTo("SPAWN");
        assertThat(cap.getValue().dedupKey()).isEqualTo("spawn:child-1");
        verify(coordinator).onDeliver("u1", "child-1");
    }

    @Test
    @DisplayName("通知模板归类：指派给成员→ASSIGN/lead；其余→MESSAGE/lead")
    void classifyTemplates() {
        assertThat(TeamDelivery.classify("[team] Task task-1 (x) was assigned to you.\n"))
                .containsExactly("ASSIGN", "lead");
        assertThat(TeamDelivery.classify("随便一条消息")).containsExactly("MESSAGE", "lead");
        assertThat(TeamDelivery.classify("[team] Task task-2 (y) failed by b.\n"))
                .containsExactly("TASK_SETTLED", "b");
    }
}
