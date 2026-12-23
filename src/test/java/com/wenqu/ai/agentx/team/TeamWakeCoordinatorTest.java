package com.wenqu.ai.agentx.team;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.user.UserIdentityService;

/** 收件箱唤醒状态机：空闲+有项才起轮；在跑/挂起/团队关闭/空队列都不起。 */
class TeamWakeCoordinatorTest {

    private TeamInboxLedger ledger;
    private SessionService sessionService;
    private ChatRunRuntime runtime;
    private TeamWakeService wakeService;
    private UserIdentityService userIdentityService;
    private TeamWakeCoordinator coordinator;

    @BeforeEach
    void setUp() {
        ledger = mock(TeamInboxLedger.class);
        sessionService = mock(SessionService.class);
        runtime = mock(ChatRunRuntime.class);
        wakeService = mock(TeamWakeService.class);
        userIdentityService = mock(UserIdentityService.class);
        coordinator = new TeamWakeCoordinator(ledger, sessionService, runtime, wakeService, userIdentityService);
        Session member = member("IDLE");
        when(sessionService.sessionById("s1")).thenReturn(member);
        when(sessionService.isTeamEnabled("root-1")).thenReturn(true);
    }

    private static Session member(String state) {
        Session s = new Session();
        s.setId("s1");
        s.setKind(SessionService.KIND_TEAM);
        s.setRootSessionId("root-1");
        s.setUserId("u1");
        s.setMemberState(state);
        return s;
    }

    @Test
    @DisplayName("空闲 + 收件箱非空 → 起且只起一轮；轮收尾队列为空则不再补轮")
    void idleWithPendingWakesOnce() {
        when(ledger.hasPending("s1")).thenReturn(true, false);
        when(ledger.countApplied("s1")).thenReturn(0);
        when(wakeService.execute("u1", "s1")).thenReturn(true);

        coordinator.reconcile(null, "s1", "deliver");

        verify(wakeService, timeout(1500).times(1)).execute("u1", "s1");
    }

    @Test
    @DisplayName("活轮在跑 + 新项到达 → 不另起一轮（等 InboxMiddleware drain / 轮收尾再查余量）")
    void runningTurnDoesNotWake() {
        when(runtime.turnIdOf("s1")).thenReturn("turn-active");
        when(ledger.hasPending("s1")).thenReturn(true);

        coordinator.reconcile(null, "s1", "deliver");

        verify(wakeService, after(200).never()).execute(anyString(), anyString());
    }

    @Test
    @DisplayName("收件箱为空 → 不起轮")
    void emptyInboxDoesNotWake() {
        when(ledger.hasPending("s1")).thenReturn(false);

        coordinator.reconcile(null, "s1", "turn-finished");

        verify(wakeService, after(200).never()).execute(anyString(), anyString());
    }

    @Test
    @DisplayName("成员挂起/停止（自动补轮场景）/团队关闭 → 不唤醒，队列原地保留")
    void suspendedOrStoppedDoesNotWake() {
        when(sessionService.sessionById("s1")).thenReturn(member("SUSPENDED"));
        when(ledger.hasPending("s1")).thenReturn(true);
        coordinator.reconcile(null, "s1", "deliver");

        when(sessionService.sessionById("s1")).thenReturn(member("STOPPED"));
        coordinator.reconcile(null, "s1", "turn-finished");

        when(sessionService.sessionById("s1")).thenReturn(member("IDLE"));
        when(sessionService.isTeamEnabled("root-1")).thenReturn(false);
        coordinator.reconcile(null, "s1", "deliver");

        verify(wakeService, after(200).never()).execute(anyString(), anyString());
    }

    @Test
    @DisplayName("显式叫停的成员收到新投递 → 允许重新唤醒")
    void stoppedMemberWakesOnNewDelivery() {
        when(sessionService.sessionById("s1")).thenReturn(member("STOPPED"));
        when(ledger.hasPending("s1")).thenReturn(true, false);
        when(ledger.countApplied("s1")).thenReturn(0);
        when(wakeService.execute("u1", "s1")).thenReturn(true);

        coordinator.reconcile(null, "s1", "deliver");

        verify(wakeService, timeout(1500).times(1)).execute("u1", "s1");
    }

    @Test
    @DisplayName("抢不到轮锁（execute=false）→ 不记失败、不反复起轮")
    void rejectedWakeDoesNotLoop() {
        when(ledger.hasPending("s1")).thenReturn(true);
        when(wakeService.execute(eq("u1"), eq("s1"))).thenReturn(false);

        coordinator.reconcile(null, "s1", "deliver");

        verify(wakeService, timeout(1500).times(1)).execute("u1", "s1");
        verify(wakeService, after(200).times(1)).execute("u1", "s1");
    }

    @Test
    @DisplayName("根会话（lead）同样走队列：团队开启 + 有空闲 + 有项 → 起轮")
    void rootSessionWakesWhenTeamEnabled() {
        Session root = new Session();
        root.setId("root-1");
        root.setUserId("u1");
        when(sessionService.sessionById("root-1")).thenReturn(root);
        when(ledger.hasPending("root-1")).thenReturn(true, false);
        when(wakeService.execute("u1", "root-1")).thenReturn(true);

        coordinator.reconcile(null, "root-1", "deliver");

        verify(wakeService, timeout(1500).times(1)).execute("u1", "root-1");
    }
}
