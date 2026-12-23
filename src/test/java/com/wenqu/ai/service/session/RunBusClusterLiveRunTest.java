package com.wenqu.ai.service.session;

import java.util.LinkedHashSet;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.util.RedisUtil;

/**
 * 跨副本轮登记按宿主租约判活，并由巡检回收宿主已不在的残留登记——
 * 否则探测/接流会一直向空气要快照直到超时（前端无限重挂）。
 */
class RunBusClusterLiveRunTest {

    private final RedisUtil redisUtil = mock(RedisUtil.class);
    private final ReplicaCoordination coord = mock(ReplicaCoordination.class);
    private final RunBusCluster cluster = new RunBusCluster(redisUtil, coord, "single");

    @Test
    @DisplayName("宿主租约已消失：读路径判为无轮，不顺手写 Redis")
    void deadHostRunIsNotLive() {
        when(redisUtil.hashEntries("wenqu:run:s1")).thenReturn(Map.of(
                "replica", "gone-node#dead", "turnId", "t1", "userId", "u1"));
        when(coord.ownerAlive("gone-node#dead")).thenReturn(false);

        assertThat(cluster.liveRun("s1")).isNull();
        assertThat(cluster.remoteRun("s1")).isNull();
        verify(redisUtil, never()).deleteObject(anyString());
    }

    @Test
    @DisplayName("巡检回收：只摘宿主已不在的轮登记，存活宿主与观众格不动")
    void reaperRemovesOnlyDeadHostRuns() {
        when(redisUtil.scan("wenqu:run:*")).thenReturn(new LinkedHashSet<>(
                java.util.List.of("wenqu:run:dead-s", "wenqu:run:live-s", "wenqu:run:views:dead-s")));
        when(redisUtil.hashEntries("wenqu:run:dead-s")).thenReturn(Map.of("replica", "gone#dead"));
        when(redisUtil.hashEntries("wenqu:run:live-s")).thenReturn(Map.of("replica", "node-b#bbb"));
        when(coord.ownerAlive("gone#dead")).thenReturn(false);
        when(coord.ownerAlive("node-b#bbb")).thenReturn(true);

        assertThat(cluster.reapStaleRuns()).isEqualTo(1);
        verify(redisUtil).deleteObject("wenqu:run:dead-s");
        verify(redisUtil, never()).deleteObject("wenqu:run:live-s");
        verify(redisUtil, never()).deleteObject("wenqu:run:views:dead-s");
    }

    @Test
    @DisplayName("宿主租约仍在：别的副本的轮视为在跑，不摘登记")
    void liveRemoteHostIsReturned() {
        when(coord.replicaId()).thenReturn("me#aaa");
        when(redisUtil.hashEntries("wenqu:run:s1")).thenReturn(Map.of(
                "replica", "node-b#bbb", "turnId", "t1", "userId", "u1"));
        when(coord.ownerAlive("node-b#bbb")).thenReturn(true);

        assertThat(cluster.remoteRun("s1")).containsEntry("replica", "node-b#bbb");
        assertThat(cluster.hostedElsewhere("s1")).isTrue();
        assertThat(cluster.runAliveAnywhere("s1")).isTrue();
        verify(redisUtil, never()).deleteObject(anyString());
    }

    @Test
    @DisplayName("本副本登记的轮不算远端主持")
    void localRegistrationIsNotRemote() {
        when(coord.replicaId()).thenReturn("me#aaa");
        when(redisUtil.hashEntries("wenqu:run:s1")).thenReturn(Map.of(
                "replica", "me#aaa", "turnId", "t1", "userId", "u1"));
        when(coord.ownerAlive("me#aaa")).thenReturn(true);

        assertThat(cluster.remoteRun("s1")).isNull();
        assertThat(cluster.liveRun("s1")).containsEntry("replica", "me#aaa");
        verify(redisUtil, never()).deleteObject(anyString());
    }
}
