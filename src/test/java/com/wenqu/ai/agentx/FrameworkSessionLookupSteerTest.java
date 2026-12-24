package com.wenqu.ai.agentx;

import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import io.agentscope.core.session.SessionEvent;
import io.agentscope.harness.agent.session.AgentSession;

/**
 * AgentScope 的 steer 只在有活 task 时收；审批/提问挂起期的插话走框架原生 inject（下一步再认领）。
 */
class FrameworkSessionLookupSteerTest {

    private AgentSession session;
    private FrameworkSessionLookup lookup;

    @BeforeEach
    void setUp() {
        FrameworkSessionStore store = new FrameworkSessionStore();
        session = mock(AgentSession.class);
        store.held.put("u1|s1", new FrameworkSessions.Held(null, session, "model", "binding"));
        lookup = new FrameworkSessionLookup(store);
    }

    @Test
    @DisplayName("正常执行中的插话仍走 AgentScope steer，不进 inject")
    void activeStepUsesSteer() {
        when(session.steer("改方向")).thenReturn(new AgentSession.InputReceipt("r-steer", "t1"));

        assertThat(lookup.steer("u1", "s1", "改方向")).isEqualTo("r-steer");
        verify(session, never()).inject(anyString());
    }

    @Test
    @DisplayName("审批挂起：steer 无 task 时用原生 inject 写入下一步收件箱")
    void pendingInteractionFallsBackToNativeInject() {
        when(session.steer("卡了吗")).thenThrow(new IllegalStateException(
                "No running task accepts steering; submit or resume explicitly"));
        when(session.pending()).thenReturn(Map.of("approval-1", mock(SessionEvent.class)));
        when(session.inject("卡了吗")).thenReturn(new AgentSession.InputReceipt("r-inject", "t1"));

        assertThat(lookup.steer("u1", "s1", "卡了吗")).isEqualTo("r-inject");
        verify(session).inject("卡了吗");
    }

    @Test
    @DisplayName("确实没有在跑的轮/待办时仍拒收，不能把 inject 遗留到未来轮次")
    void noPendingInteractionStillRejected() {
        when(session.steer("插一句")).thenThrow(new IllegalStateException(
                "No running task accepts steering; submit or resume explicitly"));
        when(session.pending()).thenReturn(Map.of());

        assertThat(lookup.steer("u1", "s1", "插一句")).isNull();
        verify(session, never()).inject(anyString());
    }
}
