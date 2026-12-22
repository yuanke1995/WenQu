package com.wenqu.ai.agentx;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.wenqu.ai.agent.tool.ToolFamily;
import com.wenqu.ai.agent.tool.ToolRegistry;

/**
 * 工具卡随帧下发属性里的「工具族」解析：类别是后端事实（{@link ToolFamily#code()}），
 * 前端只做展示投影——{@code session_search} 这类名字含 search 的框架原生工具不能被误归知识库。
 */
class ToolDisplayNamesTest {

    @Test
    @DisplayName("族解析：注册中心按名查，框架侧别名 search_knowledge 回查注册名 searchKnowledge")
    void familyResolvesThroughRegistryAndAlias() {
        ToolRegistry registry = mock(ToolRegistry.class);
        when(registry.familyOf("searchKnowledge")).thenReturn(ToolFamily.KNOWLEDGE);
        when(registry.familyOf("webSearch")).thenReturn(ToolFamily.WEBSEARCH);
        when(registry.familyOf("webFetch")).thenReturn(ToolFamily.WEBSEARCH);
        when(registry.familyOf("read_file")).thenReturn(ToolFamily.SANDBOX);
        ToolDisplayNames names = new ToolDisplayNames(registry, null);

        assertThat(names.family("searchKnowledge")).isEqualTo("knowledge");
        assertThat(names.family("search_knowledge")).isEqualTo("knowledge");
        assertThat(names.family("webSearch")).isEqualTo("websearch");
        assertThat(names.family("webFetch")).isEqualTo("websearch");
        assertThat(names.family("read_file")).isEqualTo("sandbox");
    }

    @Test
    @DisplayName("框架原生工具不在注册中心：查不到族返回 null，不猜成知识库")
    void frameworkNativeToolHasNoFamily() {
        ToolRegistry registry = mock(ToolRegistry.class);
        ToolDisplayNames names = new ToolDisplayNames(registry, null);

        assertThat(names.family("session_search")).isNull();
        assertThat(names.family("memory_search")).isNull();
        assertThat(names.family("")).isNull();
        assertThat(names.family(null)).isNull();
    }

    @Test
    @DisplayName("putDisplayFields 写入 family；取不到族时不写该字段")
    void putDisplayFieldsWritesFamilyWhenResolved() {
        ToolRegistry registry = mock(ToolRegistry.class);
        when(registry.familyOf("searchKnowledge")).thenReturn(ToolFamily.KNOWLEDGE);
        ToolDisplayNames names = new ToolDisplayNames(registry, null);

        Map<String, Object> kb = new LinkedHashMap<>();
        names.putDisplayFields(kb, "u1", "searchKnowledge");
        assertThat(kb.get("family")).isEqualTo("knowledge");

        Map<String, Object> session = new LinkedHashMap<>();
        names.putDisplayFields(session, "u1", "session_search");
        assertThat(session).doesNotContainKey("family");
    }
}
