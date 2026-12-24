package com.wenqu.ai.agentx.team;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.mapper.TeamInboxItemMapper;
import com.wenqu.ai.model.TeamInboxItem;
import com.wenqu.ai.service.chat.SessionLiveHub;
import com.wenqu.ai.vo.team.TeamInboxVo;
import io.agentscope.harness.agent.bus.BusEntry;
import reactor.core.publisher.Mono;

/** 团队收件箱账本：单一投递入口、drain 置已读并过滤已取消、取消、对账与队列投影。 */
class TeamInboxLedgerTest {

    private TeamInboxItemMapper mapper;
    private WenquRedisMessageBus bus;
    private ChatRunRuntime runtime;
    private SessionLiveHub liveHub;
    private TeamInboxLedger ledger;

    @BeforeEach
    void setUp() {
        mapper = mock(TeamInboxItemMapper.class);
        bus = mock(WenquRedisMessageBus.class);
        runtime = mock(ChatRunRuntime.class);
        liveHub = mock(SessionLiveHub.class);
        when(bus.inboxPush(anyString(), any())).thenReturn(Mono.empty());
        ledger = new TeamInboxLedger(mapper, bus, runtime, liveHub);
    }

    private static TeamInboxItem item(String id, String status) {
        TeamInboxItem it = new TeamInboxItem();
        it.setId(id);
        it.setRootSessionId("root-1");
        it.setTargetSessionId("child-1");
        it.setMemberName("a");
        it.setKind("MESSAGE");
        it.setSender("lead");
        it.setText("请认领 task-1，计算 1+1，用 completeTask 提交结果。");
        it.setStatus(status);
        it.setInboxPushed("QUEUED".equals(status) ? 0 : 1);
        it.setAttempts(0);
        it.setCreatedAt(LocalDateTime.now());
        return it;
    }

    @Test
    @DisplayName("投递：先落账本 QUEUED，再把 id/hint/source 写进框架 inbox，并推队列事件")
    @SuppressWarnings("unchecked")
    void deliverPersistsAndPushesHint() {
        when(mapper.insert(any(TeamInboxItem.class))).thenReturn(1);
        when(mapper.claimPush(anyString())).thenReturn(1);

        TeamInboxItem row = ledger.deliver(new TeamInboxLedger.Delivery("root-1", "child-1", "a",
                "MESSAGE", "lead", "请认领 task-1", null));

        ArgumentCaptor<TeamInboxItem> inserted = ArgumentCaptor.forClass(TeamInboxItem.class);
        verify(mapper).insert(inserted.capture());
        assertThat(inserted.getValue().getStatus()).isEqualTo("QUEUED");
        assertThat(inserted.getValue().getText()).isEqualTo("请认领 task-1");
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(bus).inboxPush(eq("child-1"), payload.capture());
        assertThat(payload.getValue().get("id")).isEqualTo(row.getId());
        assertThat(String.valueOf(payload.getValue().get("hint")))
                .contains("请认领 task-1").contains("<system-notification>");
        assertThat(payload.getValue().get("source")).isEqualTo("team_event");
        verify(liveHub).publish(eq("root-1"), eq("team_inbox"), anyString());
        verify(liveHub).publish(eq("child-1"), eq("team_inbox"), anyString());
    }

    @Test
    @DisplayName("同 dedupKey 重复投递：直接返回已有行，不重复入队")
    void deliverDeduplicates() {
        TeamInboxItem exists = item("i-exist", "QUEUED");
        when(mapper.byDedupKey("spawn:child-1")).thenReturn(exists);

        TeamInboxItem got = ledger.deliver(new TeamInboxLedger.Delivery("root-1", "child-1", "a",
                "SPAWN", "system", "你已被加入团队", "spawn:child-1"));

        assertThat(got.getId()).isEqualTo("i-exist");
        verify(mapper, never()).insert(any(TeamInboxItem.class));
        verify(bus, never()).inboxPush(anyString(), any());
    }

    @Test
    @DisplayName("drain 拦截：QUEUED 置 APPLIED 并记录 turnId；DROPPED 项不再放行给模型")
    void drainMarksAppliedAndDropsCancelled() {
        TeamInboxItem ok = item("i1", "QUEUED");
        TeamInboxItem cancelled = item("i2", "DROPPED");
        TeamInboxItem applied = item("i1", "APPLIED");
        when(mapper.byIds(List.of("i1", "i2"))).thenReturn(List.of(ok, cancelled));
        when(mapper.byIds(List.of("i1"))).thenReturn(List.of(applied));
        when(mapper.markApplied(eq(List.of("i1")), eq("turn-9"), any(LocalDateTime.class))).thenReturn(1);
        when(runtime.turnIdOf("child-1")).thenReturn("turn-9");
        List<BusEntry> drained = new ArrayList<>(List.of(
                new BusEntry("e1", Map.of("id", "i1", "hint", "h")),
                new BusEntry("e2", Map.of("id", "i2", "hint", "h"))));

        List<BusEntry> kept = ledger.onDrain("child-1", drained);

        assertThat(kept).extracting(BusEntry::entryId).containsExactly("e1");
        verify(mapper).markApplied(eq(List.of("i1")), eq("turn-9"), any(LocalDateTime.class));
        verify(liveHub).publish(eq("child-1"), eq("team_inbox"), anyString());
    }

    @Test
    @DisplayName("取消：只对 QUEUED CAS 成功才移出 Redis inbox，并留 DROPPED 审计")
    void dropOnlyCancelsQueued() {
        TeamInboxItem queued = item("i1", "QUEUED");
        when(mapper.byId("i1")).thenReturn(queued);
        when(mapper.markDropped("i1", "root-1", "用户取消，未送达")).thenReturn(1);
        when(bus.removeFromInbox("child-1", "i1")).thenReturn(true);

        assertThat(ledger.drop("root-1", "i1")).isTrue();

        verify(bus).removeFromInbox("child-1", "i1");
        verify(liveHub).publish(eq("root-1"), eq("team_inbox"), anyString());
        when(mapper.byId("i1")).thenReturn(item("i1", "APPLIED"));
        when(mapper.markDropped("i1", "root-1", "用户取消，未送达")).thenReturn(0);
        assertThat(ledger.drop("root-1", "i1")).isFalse();
    }

    @Test
    @DisplayName("对账：未写入的重试入队；已写但不在 inbox 队列里的收敛为 APPLIED")
    void repairRetriesUnpushedAndSweepsConsumed() {
        TeamInboxItem pending = item("i1", "QUEUED");
        TeamInboxItem stale = item("i2", "QUEUED");
        stale.setInboxPushed(1);
        when(mapper.unpushed("child-1")).thenReturn(List.of(pending));
        when(mapper.claimPush("i1")).thenReturn(1);
        when(mapper.pushedStale("child-1", 8)).thenReturn(List.of(stale));
        when(bus.inboxPayloadIds("child-1")).thenReturn(List.of());
        when(mapper.markApplied(eq(List.of("i2")), eq(null), any(LocalDateTime.class))).thenReturn(1);

        ledger.repair("child-1");

        verify(bus).inboxPush(eq("child-1"), any());
        verify(mapper).markApplied(eq(List.of("i2")), eq(null), any(LocalDateTime.class));
    }

    @Test
    @DisplayName("队列投影：QUEUED 全量 + 最近 APPLIED，正文截断")
    void queueWorkspacesQueuedAndApplied() {
        TeamInboxItem queued = item("i1", "QUEUED");
        queued.setText("长".repeat(300));
        TeamInboxItem applied = item("i2", "APPLIED");
        applied.setAppliedAt(LocalDateTime.now());
        applied.setTurnId("turn-1");
        when(mapper.listQueuedByRoot("root-1")).thenReturn(List.of(queued));
        when(mapper.listAppliedByRoot("root-1", 20)).thenReturn(List.of(applied));

        TeamInboxVo vo = ledger.queue("root-1", null, true, 20);

        assertThat(vo.queued()).isEqualTo(1);
        assertThat(vo.items()).hasSize(2);
        assertThat(vo.items().get(0).textPreview()).hasSize(241).endsWith("…");
        assertThat(vo.items().get(1).status()).isEqualTo("APPLIED");
        assertThat(vo.items().get(1).turnId()).isEqualTo("turn-1");
        verify(mapper, never()).listQueuedByTarget(anyString(), anyString());
    }

    @Test
    @DisplayName("hasPending：以 Redis inbox 是否非空为调度真相，并先触发对账")
    void hasPendingReflectsRedis() {
        when(bus.inboxHasPending("child-1")).thenReturn(true);
        assertThat(ledger.hasPending("child-1")).isTrue();
        verify(mapper).unpushed("child-1");
        verify(mapper).pushedStale(eq("child-1"), anyInt());
    }
}
