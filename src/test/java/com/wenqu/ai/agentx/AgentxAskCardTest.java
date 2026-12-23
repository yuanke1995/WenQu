package com.wenqu.ai.agentx;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.service.config.ConfigService;

/**
 * 提问卡载荷：模型没给 topic 时不下发该字段，由前端回落中文默认标题——
 * 不能拿工具名 askUser 兜底，否则界面标签会把英文裸名露给用户。
 */
class AgentxAskCardTest {

    private AgentxAskCard card() {
        ConfigService config = mock(ConfigService.class);
        when(config.getLong("chat.askTimeoutMs", 3600000L)).thenReturn(3600000L);
        return new AgentxAskCard(config);
    }

    @Test
    @DisplayName("单题缺 topic：不下发 topic，不拿工具名兜底")
    void blankTopicIsOmitted() {
        JSONObject payload = JSON.parseObject(card().askCard("a1",
                Map.of("question", "要给哪个求和？", "options", List.of("已有函数：推荐"))));
        JSONObject q = payload.getJSONArray("questions").getJSONObject(0);

        assertThat(q.containsKey("topic")).isFalse();
        assertThat(q.getString("question")).isEqualTo("要给哪个求和？");
    }

    @Test
    @DisplayName("单题带 topic：原样保留")
    void modelTopicIsKept() {
        JSONObject payload = JSON.parseObject(card().askCard("a2",
                Map.of("topic", "求和方式", "question", "要给哪个求和？")));
        JSONObject q = payload.getJSONArray("questions").getJSONObject(0);

        assertThat(q.getString("topic")).isEqualTo("求和方式");
    }
}
