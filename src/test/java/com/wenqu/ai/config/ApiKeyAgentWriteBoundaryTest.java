package com.wenqu.ai.config;

import java.lang.reflect.Method;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class ApiKeyAgentWriteBoundaryTest {

    private static boolean keyDenied(String method, String path) throws Exception {
        Method m = SecurityConfig.class.getDeclaredMethod("isKeyDeniedEndpoint", String.class, String.class);
        m.setAccessible(true);
        return (Boolean) m.invoke(null, method, path);
    }

    @Test
    @DisplayName("API Key 不能写智能体配置，只保留只读与问答链路")
    void apiKeyCannotMutateAgents() throws Exception {
        assertThat(keyDenied("POST", "/api/ai/agent")).isTrue();
        assertThat(keyDenied("PUT", "/api/ai/agent/a1")).isTrue();
        assertThat(keyDenied("PUT", "/api/ai/agent/a1/share")).isTrue();
        assertThat(keyDenied("DELETE", "/api/ai/agent/a1")).isTrue();
        assertThat(keyDenied("POST", "/api/ai/agent/a1/rollback")).isTrue();
        assertThat(keyDenied("POST", "/api/ai/agent/batch-delete")).isTrue();
        // 只读端点不受影响
        assertThat(keyDenied("GET", "/api/ai/agent/list")).isFalse();
        assertThat(SecurityConfig.isPublicUserEndpoint("GET", "/api/ai/agent/available")).isTrue();
    }
}
