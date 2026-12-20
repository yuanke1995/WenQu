package com.wenqu.ai.config;

import com.wenqu.ai.startup.ApiEndpointScanner;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 公开端点清单的一致性守卫（单向蕴含）。
 * <p>{@link ApiEndpointScanner#PUBLIC_ENDPOINTS} 是「扫描器标注自检豁免」的端点集——语义上被宣布为公开。
 * 若某个端点在这里，运行时却不被 {@link SecurityConfig#isPublicChannelEndpoint} 放行，
 * 就会出现「扫描器以为公开、实际 403」的静默错位。本测试钉住：清单里的每个端点运行时确实公开。
 * <p>反向（运行时公开但不在清单）不强制——运行时公开集合远大于此清单（它是标注豁免子集），
 * 强求相等会误报。
 */
class PublicEndpointConsistencyTest {

    @SuppressWarnings("unchecked")
    private static Set<String> publicEndpoints() throws Exception {
        Field f = ApiEndpointScanner.class.getDeclaredField("PUBLIC_ENDPOINTS");
        f.setAccessible(true);
        return (Set<String>) f.get(null);
    }

    @Test
    void everyDeclaredPublicEndpointIsActuallyPublicAtRuntime() throws Exception {
        Set<String> endpoints = publicEndpoints();
        assertFalse(endpoints.isEmpty(), "PUBLIC_ENDPOINTS 不应为空");

        for (String entry : endpoints) {
            String[] parts = entry.split(" ", 2);
            String method = parts[0];
            String path = parts[1];
            assertTrue(SecurityConfig.isPublicChannelEndpoint(method, path)
                            || SecurityConfig.isPublicUserEndpoint(method, path),
                    "扫描器宣布公开、运行时却未放行的端点：" + entry);
        }
    }
}
