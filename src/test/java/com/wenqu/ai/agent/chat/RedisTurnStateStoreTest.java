package com.wenqu.ai.agent.chat;

import com.wenqu.ai.service.ReplicaCoordination;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RedisTurnStateStoreTest {

    private final ReplicaCoordination coordination = mock(ReplicaCoordination.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ValueOperations<String, String> values = mock(ValueOperations.class);

    @Test
    void tryAcquireDelegatesToLease() {
        when(coordination.acquireOrThrow(eq("wenqu:turn:in-flight:s1"), any(Duration.class))).thenReturn(true);
        RedisTurnStateStore store = new RedisTurnStateStore(coordination, redis);

        assertTrue(store.tryAcquire("s1"));
    }

    @Test
    void acquireFailureIsReturnedAsHeld() {
        when(coordination.acquireOrThrow(eq("wenqu:turn:in-flight:s1"), any(Duration.class))).thenReturn(false);
        RedisTurnStateStore store = new RedisTurnStateStore(coordination, redis);

        assertFalse(store.tryAcquire("s1"));
    }

    @Test
    void startupClearsLocksWhoseHolderIsGone() {
        when(redis.opsForValue()).thenReturn(values);
        when(redis.keys("wenqu:turn:in-flight:*")).thenReturn(ordered("k1", "k2"));
        when(values.get("k1")).thenReturn("dead-node#aaa");
        when(values.get("k2")).thenReturn(null);
        when(coordination.held("wenqu:replica:dead-node#aaa")).thenReturn(false);
        RedisTurnStateStore store = new RedisTurnStateStore(coordination, redis);

        store.clearStaleOnStartup();

        verify(redis).delete("k1");
        verify(redis).delete("k2");
    }

    @Test
    void startupKeepsLocksHeldByLiveReplica() {
        when(redis.opsForValue()).thenReturn(values);
        when(redis.keys("wenqu:turn:in-flight:*")).thenReturn(ordered("live"));
        when(values.get("live")).thenReturn("node-b#bbb");
        when(coordination.held("wenqu:replica:node-b#bbb")).thenReturn(true);
        RedisTurnStateStore store = new RedisTurnStateStore(coordination, redis);

        store.clearStaleOnStartup();

        verify(redis, never()).delete("live");
    }

    @Test
    void emptyRegistryDoesNothing() {
        when(redis.keys("wenqu:turn:in-flight:*")).thenReturn(ordered());
        RedisTurnStateStore store = new RedisTurnStateStore(coordination, redis);

        store.clearStaleOnStartup();

        verifyNoInteractions(coordination);
    }

    /** keys() 返回 Set；用 LinkedHashSet 保住断言顺序，读起来更直观。 */
    private static Set<String> ordered(String... values) {
        return new LinkedHashSet<>(java.util.Arrays.asList(values));
    }
}
