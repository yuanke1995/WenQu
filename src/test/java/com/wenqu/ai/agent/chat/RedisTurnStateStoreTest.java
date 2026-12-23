package com.wenqu.ai.agent.chat;

import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.wenqu.ai.service.session.ReplicaCoordination;
import com.wenqu.ai.util.RedisUtil;

class RedisTurnStateStoreTest {

    private final ReplicaCoordination coordination = mock(ReplicaCoordination.class);
    private final RedisUtil redisUtil = mock(RedisUtil.class);

    @Test
    void tryAcquireDelegatesToLease() {
        when(coordination.acquireOrThrow(eq("wenqu:turn:in-flight:s1"), any(Duration.class))).thenReturn(true);
        RedisTurnStateStore store = new RedisTurnStateStore(coordination, redisUtil);

        assertTrue(store.tryAcquire("s1"));
    }

    @Test
    void acquireFailureIsReturnedAsHeld() {
        when(coordination.acquireOrThrow(eq("wenqu:turn:in-flight:s1"), any(Duration.class))).thenReturn(false);
        RedisTurnStateStore store = new RedisTurnStateStore(coordination, redisUtil);

        assertFalse(store.tryAcquire("s1"));
    }

    @Test
    void startupClearsLocksWhoseHolderIsGone() {
        when(redisUtil.keys("wenqu:turn:in-flight:*")).thenReturn(ordered("k1", "k2"));
        when(redisUtil.getString("k1")).thenReturn("dead-node#aaa");
        when(redisUtil.getString("k2")).thenReturn(null);
        when(coordination.ownerAlive("dead-node#aaa")).thenReturn(false);
        RedisTurnStateStore store = new RedisTurnStateStore(coordination, redisUtil);

        store.clearStaleOnStartup();

        verify(redisUtil).deleteObject("k1");
        verify(redisUtil).deleteObject("k2");
    }

    @Test
    void startupKeepsLocksHeldByLiveReplica() {
        when(redisUtil.keys("wenqu:turn:in-flight:*")).thenReturn(ordered("live"));
        when(redisUtil.getString("live")).thenReturn("node-b#bbb");
        when(coordination.ownerAlive("node-b#bbb")).thenReturn(true);
        RedisTurnStateStore store = new RedisTurnStateStore(coordination, redisUtil);

        store.clearStaleOnStartup();

        verify(redisUtil, never()).deleteObject("live");
    }

    @Test
    void acquireReclaimsLockWhoseHolderIsGone() {
        when(coordination.acquireOrThrow(eq("wenqu:turn:in-flight:s1"), any(Duration.class))).thenReturn(false);
        when(redisUtil.getString("wenqu:turn:in-flight:s1")).thenReturn("gone-node#aaa");
        when(coordination.ownerAlive("gone-node#aaa")).thenReturn(false);
        when(coordination.replicaId()).thenReturn("me#111");
        when(redisUtil.execute(any(), any(), any(Object[].class))).thenReturn(1L);
        RedisTurnStateStore store = new RedisTurnStateStore(coordination, redisUtil);

        assertTrue(store.tryAcquire("s1"));
        verify(redisUtil).execute(any(), eq(java.util.List.of("wenqu:turn:in-flight:s1")),
                eq("gone-node#aaa"), eq("me#111"),
                eq(String.valueOf(Duration.ofMinutes(130).toMillis())));
        verify(redisUtil, never()).deleteObject("wenqu:turn:in-flight:s1");
    }

    @Test
    void acquireLosesTakeoverWhenAnotherReplicaWonFirst() {
        when(coordination.acquireOrThrow(eq("wenqu:turn:in-flight:s1"), any(Duration.class))).thenReturn(false);
        when(redisUtil.getString("wenqu:turn:in-flight:s1")).thenReturn("gone-node#aaa");
        when(coordination.ownerAlive("gone-node#aaa")).thenReturn(false);
        when(coordination.replicaId()).thenReturn("me#111");
        when(redisUtil.execute(any(), any(), any(Object[].class))).thenReturn(0L);
        RedisTurnStateStore store = new RedisTurnStateStore(coordination, redisUtil);

        assertFalse(store.tryAcquire("s1"));
    }

    @Test
    void acquireKeepsLockHeldByLiveReplica() {
        when(coordination.acquireOrThrow(eq("wenqu:turn:in-flight:s1"), any(Duration.class))).thenReturn(false);
        when(redisUtil.getString("wenqu:turn:in-flight:s1")).thenReturn("node-b#bbb");
        when(coordination.ownerAlive("node-b#bbb")).thenReturn(true);
        RedisTurnStateStore store = new RedisTurnStateStore(coordination, redisUtil);

        assertFalse(store.tryAcquire("s1"));
        verify(redisUtil, never()).deleteObject("wenqu:turn:in-flight:s1");
    }

    @Test
    void emptyRegistryDoesNothing() {
        when(redisUtil.keys("wenqu:turn:in-flight:*")).thenReturn(ordered());
        RedisTurnStateStore store = new RedisTurnStateStore(coordination, redisUtil);

        store.clearStaleOnStartup();

        verifyNoInteractions(coordination);
    }

    /** keys() 返回 Set；用 LinkedHashSet 保住断言顺序，读起来更直观。 */
    private static Set<String> ordered(String... values) {
        return new LinkedHashSet<>(java.util.Arrays.asList(values));
    }
}
