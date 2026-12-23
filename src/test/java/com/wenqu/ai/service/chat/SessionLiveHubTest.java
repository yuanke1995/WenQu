package com.wenqu.ai.service.chat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;

/**
 * 会话级事件中心：snapshot/seq/resync 语义、按会话隔离、心跳与断订阅摘除。
 */
class SessionLiveHubTest {

    private static List<String> dataFrames(CollectingSseEmitter e) {
        List<String> out = new ArrayList<>();
        for (String f : e.frames()) {
            int i = f.indexOf("data:");
            if (i >= 0) { out.add(f.substring(i + 5).trim()); }
        }
        return out;
    }

    @Test
    @DisplayName("首次订阅先给 snapshot（seq=0、resync=false、带业务快照）")
    void firstSubscribeSendsSnapshot() {
        SessionLiveHub hub = new SessionLiveHub();
        CollectingSseEmitter emitter = new CollectingSseEmitter();
        hub.subscribe("s1", null, Map.of("running", true, "turnId", "t1"), emitter);
        List<String> frames = dataFrames(emitter);
        assertThat(frames).hasSize(1);
        JSONObject outer = JSON.parseObject(frames.get(0));
        JSONObject content = JSON.parseObject(outer.getString("content"));
        assertThat(outer.getString("type")).isEqualTo("snapshot");
        assertThat(outer.getLong("seq")).isZero();
        assertThat(content.getBoolean("running")).isTrue();
        assertThat(content.getBoolean("resync")).isFalse();
    }

    @Test
    @DisplayName("publish 递增 seq 并扇出到该会话订阅者；不同会话互不干扰")
    void publishFansOutPerSession() {
        SessionLiveHub hub = new SessionLiveHub();
        CollectingSseEmitter a = new CollectingSseEmitter();
        CollectingSseEmitter b = new CollectingSseEmitter();
        hub.subscribe("s1", null, Map.of(), a);
        hub.subscribe("s2", null, Map.of(), b);
        hub.publish("s1", "team_task", "{\"taskId\":\"task-1\"}");
        hub.publish("s1", "turn_started", "{\"turnId\":\"t1\"}");
        hub.publish("s2", "team_member", "{}");
        List<String> fa = dataFrames(a);
        List<String> fb = dataFrames(b);
        assertThat(fa).hasSize(3);
        assertThat(fa.get(1)).contains("\"type\":\"team_task\"").contains("\"seq\":1");
        assertThat(fa.get(2)).contains("\"type\":\"turn_started\"").contains("\"seq\":2");
        assertThat(fb).hasSize(2);
        assertThat(fb.get(1)).contains("\"type\":\"team_member\"").contains("\"seq\":1");
    }

    @Test
    @DisplayName("重连 afterSeq 与当前 seq 不一致 → snapshot.resync=true；相等则 false")
    void resyncReflectsSeqGap() {
        SessionLiveHub hub = new SessionLiveHub();
        CollectingSseEmitter first = new CollectingSseEmitter();
        hub.subscribe("s1", null, Map.of(), first);
        hub.publish("s1", "team_task", "{}");
        hub.publish("s1", "team_task", "{}");

        CollectingSseEmitter stale = new CollectingSseEmitter();
        hub.subscribe("s1", 1L, Map.of(), stale);
        JSONObject staleContent = JSON.parseObject(JSON.parseObject(dataFrames(stale).get(0)).getString("content"));
        assertThat(staleContent.getBoolean("resync")).isTrue();
        assertThat(staleContent.getLong("seq")).isEqualTo(2L);

        CollectingSseEmitter fresh = new CollectingSseEmitter();
        hub.subscribe("s1", 2L, Map.of(), fresh);
        JSONObject freshContent = JSON.parseObject(JSON.parseObject(dataFrames(fresh).get(0)).getString("content"));
        assertThat(freshContent.getBoolean("resync")).isFalse();
        assertThat(freshContent.getLong("seq")).isEqualTo(2L);
    }

    @Test
    @DisplayName("心跳发 ping 且发送失败的订阅被摘除")
    void heartbeatPingsAndDropsBroken() {
        SessionLiveHub hub = new SessionLiveHub();
        CollectingSseEmitter ok = new CollectingSseEmitter();
        hub.subscribe("s1", null, Map.of(), ok);
        SseEmitter broken = new SseEmitter(0L) {
            @Override
            public void send(SseEventBuilder builder) { throw new IllegalStateException("closed"); }
        };
        assertThatCode(() -> hub.subscribe("s1", null, Map.of(), broken)).doesNotThrowAnyException();
        hub.heartbeat();
        assertThat(dataFrames(ok).stream().anyMatch(f -> f.contains("\"type\":\"ping\""))).isTrue();
        assertThatCode(() -> hub.heartbeat()).doesNotThrowAnyException();
    }
}
