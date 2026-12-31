package com.wenqu.ai.service.ops;

import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.quota.QuotaPolicyResolver;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.util.RedisUtil;

/** 限流令牌桶：允许 / 拒绝重试秒数 / Redis 降级 fail-closed / 策略覆盖窗口 / 总闸关闭。 */
class RateLimitServiceTest {

    private final RedisUtil redisUtil = mock(RedisUtil.class);
    private final QuotaPolicyResolver resolver = mock(QuotaPolicyResolver.class);
    private boolean enabled = true;

    @BeforeEach
    void setUp() {
        when(resolver.effectiveRate(anyString(), anyString(), any(), anyInt(), anyInt()))
                .thenAnswer(inv -> new QuotaPolicyResolver.Effective(
                        inv.getArgument(3), inv.getArgument(4), QuotaPolicyResolver.SOURCE_PLATFORM));
    }

    @Test
    void allowedConsumesTokenAndReturns() {
        when(redisUtil.execute(any(), anyList(), any(Object[].class))).thenReturn("1|9|0|6");
        service().checkRateLimit("chat", "api_key:k1");
        verify(redisUtil).execute(any(), anyList(), any(Object[].class));
    }

    @Test
    void deniedThrows429WithRetrySeconds() {
        when(redisUtil.execute(any(), anyList(), any(Object[].class))).thenReturn("0|0|18|18");
        assertThatThrownBy(() -> service().checkRateLimit("chat", "api_key:k1"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("18 秒")
                .satisfies(e -> assertThat(((BizException) e).getCode()).isEqualTo(429));
    }

    @Test
    void redisDownFailsClosedViaLocalTokenBucket() {
        when(redisUtil.execute(any(), anyList(), any(Object[].class)))
                .thenThrow(new RuntimeException("redis down"));
        RateLimitService svc = service();
        for (int i = 0; i < 10; i++) {
            svc.checkRateLimit("chat", "api_key:k1");
        }
        assertThatThrownBy(() -> svc.checkRateLimit("chat", "api_key:k1"))
                .as("容量=limit 的本进程令牌桶，耗尽即拒（fail-closed）").isInstanceOf(BizException.class);
        assertThat(svc.isRedisAvailable()).isFalse();
    }

    @Test
    void disabledMasterSwitchSkipsRedis() {
        enabled = false;
        service().checkRateLimit("chat", "api_key:k1");
        verify(redisUtil, never()).execute(any(), anyList(), any(Object[].class));
    }

    @Test
    void policyOverrideChangesLimitAndWindowInKey() {
        when(resolver.effectiveRate(anyString(), anyString(), any(), anyInt(), anyInt()))
                .thenReturn(new QuotaPolicyResolver.Effective(120, 30, QuotaPolicyResolver.SOURCE_SUBJECT));
        when(redisUtil.execute(any(), anyList(), any(Object[].class))).thenReturn("1|119|0|1");
        service().checkRateLimit("chat", "api_key:k1");
        verify(redisUtil).execute(any(), anyList(), any(Object[].class));
        // 分辨率：键含 w:30，脚本入参为 120 与 30
        verify(redisUtil).execute(any(), anyList(),
                org.mockito.ArgumentMatchers.eq("120"),
                org.mockito.ArgumentMatchers.eq("30"),
                any(String.class));
    }

    @Test
    void inspectComputesRemainingWithoutConsuming() {
        when(redisUtil.hashEntries(anyString())).thenReturn(Map.of());
        RateLimitService.Window w = service().inspect("chat", "api_key:k1");
        assertThat(w).isNotNull();
        assertThat(w.limit()).isEqualTo(10);
        assertThat(w.remaining()).isEqualTo(10);
        assertThat(w.used()).isZero();
        verify(redisUtil, never()).execute(any(), anyList(), any(Object[].class));
    }

    @Test
    void inspectUnavailableWhenRedisThrows() {
        when(redisUtil.hashEntries(anyString())).thenThrow(new RuntimeException("redis down"));
        assertThat(service().inspect("chat", "api_key:k1")).isNull();
    }

    private RateLimitService service() {
        return new RateLimitService(redisUtil, config(), resolver);
    }

    private ConfigService config() {
        return new ConfigService(null, null, null, null, null, null, null, null, null) {
            @Override
            public boolean getBoolean(String key) {
                return key.equals("ratelimit.enabled") ? enabled : false;
            }

            @Override
            public int getInt(String key, int def) {
                return def;
            }

            @Override
            public int getInt(String key) {
                return 0;
            }

            @Override
            public String get(String key) {
                return null;
            }
        };
    }
}
