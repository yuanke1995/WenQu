package com.wenqu.ai.agentx;

import com.wenqu.ai.util.RedisUtil;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TransientSessionStateTest {

    private final RedisUtil redisUtil = mock(RedisUtil.class);
    private final TransientSessionState state = new TransientSessionState(redisUtil);

    @Test
    void planOutcomeIsPersistedAndTakenOnce() {
        state.putPlanOutcome("s1", null);
        verify(redisUtil).setString("wenqu:plan:outcome:s1", "reject", Duration.ofHours(2));

        when(redisUtil.getAndDeleteString("wenqu:plan:outcome:s1")).thenReturn("approve");
        assertThat(state.takePlanOutcome("s1")).isEqualTo("approve");
        verify(redisUtil).deleteObject(List.of("wenqu:plan:revising:s1", "wenqu:plan:feedback:s1"));
    }

    @Test
    void planRevisingAndFeedbackAreSeparated() {
        state.planRevising("s1", true, "改一下");
        verify(redisUtil).setString("wenqu:plan:revising:s1", "1", Duration.ofHours(2));
        verify(redisUtil).setString("wenqu:plan:feedback:s1", "改一下", Duration.ofHours(2));

        when(redisUtil.getString("wenqu:plan:revising:s1")).thenReturn("1");
        when(redisUtil.getString("wenqu:plan:feedback:s1")).thenReturn("改一下");
        assertThat(state.isPlanRevising("s1")).isTrue();
        assertThat(state.peekPlanFeedback("s1")).isEqualTo("改一下");

        state.planRevising("s1", false, null);
        verify(redisUtil).deleteObject("wenqu:plan:revising:s1");
    }

    @Test
    void compactRequestAndRebuildMarkerArePersisted() {
        state.putCompactRequest("u1|s1", "");
        verify(redisUtil).setString("wenqu:compact:request:u1|s1", "", Duration.ofHours(2));
        when(redisUtil.getAndDeleteString("wenqu:compact:request:u1|s1")).thenReturn("");
        assertThat(state.takeCompactRequest("u1|s1")).isEmpty();

        state.markRebuildAfterCompact("u1|s1");
        verify(redisUtil).setString("wenqu:compact:rebuild:u1|s1", "1", Duration.ofHours(2));
        when(redisUtil.getAndDeleteString("wenqu:compact:rebuild:u1|s1")).thenReturn("1");
        assertThat(state.consumeRebuildAfterCompact("u1|s1")).isTrue();
    }

    @Test
    void clearRemovesWholeCluster() {
        state.clear("s1");
        verify(redisUtil).deleteObject(List.of(
                "wenqu:plan:outcome:s1", "wenqu:plan:revising:s1", "wenqu:plan:feedback:s1",
                "wenqu:compact:request:s1", "wenqu:compact:rebuild:s1"));
    }
}
