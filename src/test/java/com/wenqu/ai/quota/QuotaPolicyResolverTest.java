package com.wenqu.ai.quota;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.mapper.QuotaPolicyMapper;
import com.wenqu.ai.model.QuotaPolicy;
import com.wenqu.ai.service.config.ConfigService;

/** 配额策略解析：主体覆盖 → 租户覆盖 → 平台默认，稀疏继承与窗口覆盖。 */
class QuotaPolicyResolverTest {

    private final QuotaPolicyMapper mapper = mock(QuotaPolicyMapper.class);

    @Test
    void subjectOverrideWinsOverTenantAndPlatform() {
        when(mapper.listByTenant("t1")).thenReturn(List.of(
                policy("tenant", "t1", "rate.chat", 200, null),
                policy("api_key", "k1", "rate.chat", 120, 30)));
        QuotaPolicyResolver r = resolver(Map.of());
        QuotaPolicyResolver.Effective eff = r.effectiveRate("chat", "api_key:k1", "t1", 10, 60);
        assertThat(eff.limit()).isEqualTo(120);
        assertThat(eff.windowSeconds()).isEqualTo(30);
        assertThat(eff.source()).isEqualTo(QuotaPolicyResolver.SOURCE_SUBJECT);
    }

    @Test
    void tenantOverrideAppliesWhenNoSubjectOverride() {
        when(mapper.listByTenant("t1")).thenReturn(List.of(
                policy("tenant", "t1", "rate.chat", 200, null)));
        QuotaPolicyResolver.Effective eff = resolver(Map.of()).effectiveRate(
                "chat", "api_key:k2", "t1", 10, 60);
        assertThat(eff.limit()).isEqualTo(200);
        assertThat(eff.windowSeconds()).isEqualTo(60);
        assertThat(eff.source()).isEqualTo(QuotaPolicyResolver.SOURCE_TENANT);
    }

    @Test
    void platformDefaultWhenNoPolicyRows() {
        when(mapper.listByTenant("t1")).thenReturn(List.of());
        QuotaPolicyResolver.Effective eff = resolver(Map.of()).effectiveRate(
                "chat", "user:u1", "t1", 10, 60);
        assertThat(eff.limit()).isEqualTo(10);
        assertThat(eff.source()).isEqualTo(QuotaPolicyResolver.SOURCE_PLATFORM);
    }

    @Test
    void zeroOverrideMeansUnlimited() {
        when(mapper.listByTenant("t1")).thenReturn(List.of(policy("api_key", "k1", "rate.chat", 0, null)));
        QuotaPolicyResolver.Effective eff = resolver(Map.of()).effectiveRate(
                "chat", "api_key:k1", "t1", 10, 60);
        assertThat(eff.limit()).isZero();
        assertThat(eff.source()).isEqualTo(QuotaPolicyResolver.SOURCE_SUBJECT);
    }

    @Test
    void runDimensionUsesSubjectThenTenantThenPlatform() {
        when(mapper.listByTenant("t1")).thenReturn(List.of(policy("api_key", "k1", "concurrency.run", 16, null)));
        QuotaPolicyResolver r = resolver(Map.of());
        QuotaPolicyResolver.Effective apiKey = r.effectiveRun(
                QuotaDimension.CONCURRENCY_RUN, "api_key", "k1", "t1", 64);
        assertThat(apiKey.limit()).isEqualTo(16);
        assertThat(apiKey.source()).isEqualTo(QuotaPolicyResolver.SOURCE_SUBJECT);
        QuotaPolicyResolver.Effective other = r.effectiveRun(
                QuotaDimension.CONCURRENCY_RUN, "user", "u9", "t1", 8);
        assertThat(other.limit()).isEqualTo(8);
        assertThat(other.source()).isEqualTo(QuotaPolicyResolver.SOURCE_PLATFORM);
    }

    @Test
    void platformDefaultsComeFromConfigKeys() {
        QuotaPolicyResolver r = resolver(Map.of(
                "quota.run.maxActive.perApiKey", 99,
                "quota.suspended.maxActive.tenant", 111,
                "quota.run.maxChildrenPerParent", 5));
        assertThat(r.platformRunLimit(QuotaDimension.CONCURRENCY_RUN, "api_key")).isEqualTo(99);
        assertThat(r.platformRunLimit(QuotaDimension.CONCURRENCY_RUN, "tenant")).isEqualTo(512);
        assertThat(r.platformRunLimit(QuotaDimension.SUSPENDED_RUN, "tenant")).isEqualTo(111);
        assertThat(r.childMaxPerParent()).isEqualTo(5);
    }

    @Test
    void writeInvalidatesTenantCache() {
        when(mapper.listByTenant("t1")).thenReturn(List.of(policy("tenant", "t1", "rate.chat", 100, null)));
        QuotaPolicyResolver r = resolver(Map.of());
        assertThat(r.effectiveRate("chat", "user:u1", "t1", 10, 60).limit()).isEqualTo(100);
        when(mapper.listByTenant("t1")).thenReturn(List.of(policy("tenant", "t1", "rate.chat", 300, null)));
        assertThat(r.effectiveRate("chat", "user:u1", "t1", 10, 60).limit()).as("缓存未过期前仍读旧值").isEqualTo(100);
        r.invalidate("t1");
        assertThat(r.effectiveRate("chat", "user:u1", "t1", 10, 60).limit()).isEqualTo(300);
        verify(mapper, org.mockito.Mockito.atLeastOnce()).listByTenant("t1");
    }

    @Test
    void allowanceFollowsSubjectThenTenantThenPlatform() {
        when(mapper.listByTenant("t1")).thenReturn(List.of(
                policy("share", "s1", "allowance.share.turns", 50, null),
                policy("tenant", "t1", "allowance.share.tokens", 90000, null)));
        QuotaPolicyResolver r = resolver(Map.of());
        assertThat(r.effectiveAllowance(QuotaDimension.ALLOWANCE_SHARE_TURNS, "s1", "t1", 0).limit()).isEqualTo(50);
        assertThat(r.effectiveAllowance(QuotaDimension.ALLOWANCE_SHARE_TURNS, "s2", "t1", 0).limit()).isZero();
        assertThat(r.effectiveAllowance(QuotaDimension.ALLOWANCE_SHARE_TOKENS, "s1", "t1", 0).limit()).isEqualTo(90000);
        assertThat(r.effectiveAllowance(QuotaDimension.ALLOWANCE_SHARE_TOKENS, "s1", null, 1234).limit())
                .isEqualTo(1234);
    }

    private QuotaPolicyResolver resolver(Map<String, Integer> config) {
        return new QuotaPolicyResolver(mapper, configService(config));
    }

    private static ConfigService configService(Map<String, Integer> overrides) {
        return new ConfigService(null, null, null, null, null, null, null, null, null) {
            @Override
            public int getInt(String key, int def) {
                Integer v = overrides.get(key);
                return v == null ? def : v;
            }

            @Override
            public String get(String key) {
                return null;
            }
        };
    }

    private static QuotaPolicy policy(String subjectType, String subjectId, String dimension,
                                      int limit, Integer window) {
        QuotaPolicy p = new QuotaPolicy();
        p.setId(subjectType + "-" + subjectId + "-" + dimension);
        p.setTenantId("t1");
        p.setSubjectType(subjectType);
        p.setSubjectId(subjectId);
        p.setDimension(dimension);
        p.setLimitValue(limit);
        p.setWindowSeconds(window);
        return p;
    }
}
