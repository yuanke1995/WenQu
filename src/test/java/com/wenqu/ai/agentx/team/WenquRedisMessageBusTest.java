package com.wenqu.ai.agentx.team;

import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.util.RedisUtil;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WenquRedisMessageBusTest {

    private final RedisUtil redisUtil = mock(RedisUtil.class);
    private final WenquRedisMessageBus bus = new WenquRedisMessageBus(redisUtil);

    @Test
    void queuePushUsesRawListAndSequence() {
        when(redisUtil.listRightPush(eq("k"), anyString())).thenReturn(1L);
        when(redisUtil.increment("k:seq")).thenReturn(7L);

        String id = bus.queuePush("k", Map.of("a", 1)).block();

        assertThat(id).isEqualTo("7");
        verify(redisUtil).listRightPush(eq("k"), eq(JSON.toJSONString(Map.of("a", 1))));
        verify(redisUtil).increment("k:seq");
    }

    @Test
    void queueDrainPopsUntilEmpty() {
        when(redisUtil.listLeftPop("k")).thenReturn("{\"a\":1}", (String) null);

        assertThat(bus.queueDrain("k", 10).block()).hasSize(1);
        verify(redisUtil, times(2)).listLeftPop("k");
    }

    @Test
    void queuePeekAndDeleteUseRawPrimitives() {
        when(redisUtil.listSize("k")).thenReturn(1L);

        assertThat(bus.queuePeek("k").block()).isTrue();
        bus.queueDelete("k").block();

        verify(redisUtil).listSize("k");
        verify(redisUtil).deleteObject("k");
        verify(redisUtil).deleteObject("k:seq");
    }

    @Test
    void logAppendTrimsAndReadsRange() {
        when(redisUtil.increment("log:seq")).thenReturn(3L);
        String envelope = JSON.toJSONString(Map.of("id", "3", "p", Map.of("a", 1)));

        assertThat(bus.logAppend("log", Map.of("a", 1), 5).block()).isEqualTo("3");
        verify(redisUtil).increment("log:seq");
        verify(redisUtil).listRightPush("log", envelope);
        verify(redisUtil).listTrim("log", -5, -1);

        when(redisUtil.listRange("log")).thenReturn(List.of(envelope));
        assertThat(bus.logRead("log", "2", 10).block()).hasSize(1);
        verify(redisUtil).listRange("log");
        bus.logTrim("log").block();
        verify(redisUtil).deleteObject("log");
        verify(redisUtil).deleteObject("log:seq");
    }

    @Test
    void publishDelegatesToRawPublish() {
        bus.publish("chan", Map.of("a", 1)).block();
        verify(redisUtil).publish("chan", JSON.toJSONString(Map.of("a", 1)));
    }
}
