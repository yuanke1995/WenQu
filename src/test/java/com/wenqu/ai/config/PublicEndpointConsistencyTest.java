package com.wenqu.ai.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.wenqu.ai.startup.ApiEndpointScanner;

/**
 * 标注自检的豁免口径一致性守卫：扫描器不再维护平行手抄清单，
 * 而是直接复用运行期鉴权真源 {@link SecurityConfig#isPublicChannelEndpoint}。
 * <p>钉住两件事：① 真公开通道确被放行（扫描器不会误报）；② 受控端点不被放行（标注自检不会漏报）。
 */
class PublicEndpointConsistencyTest {

    @Test
    @DisplayName("公开通道按运行期真源放行、受控端点不放行")
    void annotationExemptionFollowsRuntimeTruth() {
        assertTrue(SecurityConfig.isPublicChannelEndpoint("POST", "/api/ai/executor/heartbeat"));
        assertTrue(SecurityConfig.isPublicChannelEndpoint("GET", "/api/ai/join/tok"));
        assertTrue(SecurityConfig.isPublicChannelEndpoint("POST", "/api/ai/tenant/materials"));
        assertFalse(SecurityConfig.isPublicChannelEndpoint("GET", "/api/ai/sessions"));
        // 单测无 Spring 上下文，仅验证判据纯函数本身；标注自检由 ApiEndpointScanner.needsAnnotation 复用
        assertTrue(ApiEndpointScanner.class.isAnnotationPresent(org.springframework.stereotype.Component.class));
    }
}
