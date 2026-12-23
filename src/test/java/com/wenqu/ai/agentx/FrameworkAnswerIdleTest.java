package com.wenqu.ai.agentx;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import io.agentscope.core.session.SessionLog;
import io.agentscope.harness.agent.session.AgentSession;

class FrameworkAnswerIdleTest {

    @Test
    void idleWhenNoLeaseOwner() {
        AgentSession session = mock(AgentSession.class);
        SessionLog log = mock(SessionLog.class);
        when(session.log()).thenReturn(log);
        when(log.head()).thenReturn(new SessionLog.Head(1L, 1L, null, 0L, null));
        assertTrue(FrameworkAnswerService.isIdle(session));
    }

    @Test
    void busyWhileLeaseAliveAndIdleAgainAfterLeaseExpires() {
        AgentSession session = mock(AgentSession.class);
        SessionLog log = mock(SessionLog.class);
        when(session.log()).thenReturn(log);
        when(log.head()).thenReturn(new SessionLog.Head(1L, 1L, "worker",
                System.currentTimeMillis() + 60_000L, null));
        assertFalse(FrameworkAnswerService.isIdle(session));
        when(log.head()).thenReturn(new SessionLog.Head(1L, 1L, "worker", 1L, null));
        assertTrue(FrameworkAnswerService.isIdle(session));
    }
}
