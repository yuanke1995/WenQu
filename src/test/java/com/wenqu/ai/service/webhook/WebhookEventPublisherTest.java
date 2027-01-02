package com.wenqu.ai.service.webhook;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.service.chat.TurnSource;

/** 事件匹配、来源过滤、载荷版本与退避计算测试。 */
class WebhookEventPublisherTest {

    private WebhookEventPublisher.Event event(String source, boolean guest) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", "completed");
        data.put("finalContent", "回答正文");
        return new WebhookEventPublisher.Event(WebhookEventPublisher.EVENT_TURN_FINISHED,
                "u1", "agt1", "sess1", "turn1", null, null, source, null, guest, false, data);
    }

    private com.wenqu.ai.model.WebhookSubscription sub(String events, String filters) {
        com.wenqu.ai.model.WebhookSubscription s = new com.wenqu.ai.model.WebhookSubscription();
        s.setId("whs1");
        s.setAgentId("agt1");
        s.setUid("u1");
        s.setUrl("https://example.com/hook");
        s.setEvents(events);
        s.setFilters(filters);
        s.setEnabled(1);
        s.setStatus(com.wenqu.ai.model.WebhookSubscription.STATUS_ACTIVE);
        return s;
    }

    @Test
    void defaultSourceFilterMatchesLegacyRule() {
        assertTrue(WebhookEventPublisher.defaultSourceAllowed(event(null, false)));
        assertTrue(WebhookEventPublisher.defaultSourceAllowed(event(TurnSource.USER, false)));
        assertFalse(WebhookEventPublisher.defaultSourceAllowed(event(TurnSource.SCHEDULED, false)));
        assertFalse(WebhookEventPublisher.defaultSourceAllowed(event(TurnSource.WORKFLOW, false)));
        assertFalse(WebhookEventPublisher.defaultSourceAllowed(event(TurnSource.TEAM, false)));
        assertFalse(WebhookEventPublisher.defaultSourceAllowed(event(TurnSource.EVAL, false)));
        assertFalse(WebhookEventPublisher.defaultSourceAllowed(event("web", true)));
    }

    @Test
    void subscriptionEventAndSourceMatching() {
        WebhookEventPublisher publisher = publisher();
        com.wenqu.ai.model.WebhookSubscription s = sub(
                "[\"agent.turn.finished\"]", "{\"sources\":[\"scheduled\"]}");
        assertTrue(publisher.matches(s, event(TurnSource.SCHEDULED, false)));
        assertTrue(publisher.matches(s, event(TurnSource.USER, false)));
        assertFalse(publisher.matches(s, event(TurnSource.WORKFLOW, false)));
        s.setStatus(com.wenqu.ai.model.WebhookSubscription.STATUS_PAUSED);
        assertFalse(publisher.matches(s, event(TurnSource.USER, false)));
    }

    @Test
    void payloadUsesEnvelope() {
        WebhookEventPublisher publisher = publisher();
        com.wenqu.ai.model.WebhookSubscription s = sub("[\"agent.turn.finished\"]", null);
        Map<String, Object> v2 = publisher.buildPayload(s, event("web", false), "evt_1");
        assertEquals("2", v2.get("version"));
        assertEquals("evt_1", v2.get("id"));
        assertEquals("agent.turn.finished", ((Map<?, ?>) v2.get("data")).get("event"));
    }

    @Test
    void readAndWriteSetsRoundTrip() {
        Set<String> set = WebhookEventPublisher.readSet(
                WebhookEventPublisher.writeSet(new java.util.LinkedHashSet<>(List.of("scheduled", "workflow"))));
        assertEquals(Set.of("scheduled", "workflow"), set);
        assertEquals(Set.of("scheduled", "workflow"),
                WebhookEventPublisher.readSources("{\"sources\":[\"scheduled\",\"workflow\"]}"));
        assertTrue(WebhookEventPublisher.readSet(null).isEmpty());
    }

    @Test
    void agentWebhookSkipsOpenRunSource() {
        ChatCommand cmd = ChatCommand.builder()
                .userId("u1").agentId("agt1").source(TurnSource.OPENRUN).sourceName("open-run").build();
        assertFalse(AgentWebhookService.topLevelAllowed(cmd));
    }

    private WebhookEventPublisher publisher() {
        return new WebhookEventPublisher(null, null, null);
    }
}
