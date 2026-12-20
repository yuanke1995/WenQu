package com.wenqu.ai.service.openrun;

import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.util.RedisUtil;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RunEventReplayTest {

    private final RedisUtil redisUtil = mock(RedisUtil.class);
    private final RunEventReplay replay = new RunEventReplay(redisUtil);

    @Test
    void markAndConsumeStoppedUseRawStringMarker() {
        replay.markStopped("r1");
        verify(redisUtil).setString("wenqu:run:stop:r1", "1", RunEventReplay.RETENTION);

        when(redisUtil.deleteObject("wenqu:run:stop:r1")).thenReturn(true);
        assertThat(replay.consumeStopped("r1")).isTrue();
    }

    @Test
    void appendPushesRawJsonAndRefreshesTtl() {
        replay.append("r1", 2L, "run.done", "{}");

        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("id", 2L);
        frame.put("event", "run.done");
        frame.put("data", "{}");
        verify(redisUtil).listRightPush("wenqu:run:events:r1", JSON.toJSONString(frame));
        verify(redisUtil).expire("wenqu:run:events:r1", RunEventReplay.RETENTION);
    }

    @Test
    void sinceReadsRawRangeAndFiltersByCursor() {
        Map<String, Object> first = Map.of("id", 1, "event", "a", "data", "{}");
        Map<String, Object> second = Map.of("id", 2, "event", "b", "data", "{}");
        when(redisUtil.listRange("wenqu:run:events:r1"))
                .thenReturn(List.of(JSON.toJSONString(first), JSON.toJSONString(second)));

        List<Map<String, Object>> out = replay.since("r1", 1L);

        assertThat(out).hasSize(1);
        assertThat(out.get(0).get("event")).isEqualTo("b");
    }

    @Test
    void availableChecksRawKeyExistence() {
        when(redisUtil.hasKey("wenqu:run:events:r1")).thenReturn(true);
        when(redisUtil.hasKey("wenqu:run:events:missing")).thenReturn(false);
        assertThat(replay.available("r1")).isTrue();
        assertThat(replay.available("missing")).isFalse();
        verify(redisUtil).hasKey("wenqu:run:events:r1");
        verify(redisUtil).hasKey("wenqu:run:events:missing");
    }
}
