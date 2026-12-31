package com.wenqu.ai.service.quota;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.wenqu.ai.mapper.ApiKeyMapper;
import com.wenqu.ai.mapper.OpenApiCallStatMapper;
import com.wenqu.ai.mapper.RunMapper;
import com.wenqu.ai.model.ApiKey;
import com.wenqu.ai.quota.QuotaPolicyResolver;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.ops.RateLimitService;
import com.wenqu.ai.vo.quota.QuotaDefaultRowVo;
import com.wenqu.ai.vo.quota.QuotaDenialOverviewVo;
import com.wenqu.ai.vo.quota.QuotaDenialSummaryVo;
import com.wenqu.ai.vo.quota.QuotaDenialVo;
import com.wenqu.ai.vo.quota.QuotaWaitingRunVo;

/** 配额总览拆出的三个数据组装器：平台默认 / 429 统计 / 挂起中的 Run。 */
class QuotaOverviewHelpersTest {

    @Test
    void platformDefaultsIncludeRatesConcurrencySuspendedAndShare() {
        RateLimitService rate = mock(RateLimitService.class);
        QuotaPolicyResolver resolver = mock(QuotaPolicyResolver.class);
        ConfigService config = mock(ConfigService.class);
        when(rate.baseWindowSeconds()).thenReturn(60);
        when(rate.platformLimitOf(anyString())).thenReturn(10);
        when(resolver.platformRunLimit(anyString(), anyString())).thenReturn(8);
        when(resolver.childMaxPerParent()).thenReturn(8);
        when(config.getInt(anyString(), anyInt())).thenReturn(0);
        List<QuotaDefaultRowVo> rows = new QuotaDefaultsService(rate, resolver, config).platformDefaults();
        assertThat(rows).extracting(QuotaDefaultRowVo::dimension)
                .contains("rate.chat", "concurrency.run", "concurrency.child", "suspended.run",
                        "allowance.share.turns", "allowance.share.tokens");
        assertThat(rows).filteredOn(r -> "rate.chat".equals(r.dimension()))
                .singleElement().satisfies(r -> {
                    assertThat(r.limit()).isEqualTo(10);
                    assertThat(r.windowSeconds()).isEqualTo(60);
                    assertThat(r.subjectType()).isNull();
                });
    }

    @Test
    void deniedStatsSum429AndGroupByDimension() {
        ApiKeyMapper keyMapper = mock(ApiKeyMapper.class);
        OpenApiCallStatMapper statMapper = mock(OpenApiCallStatMapper.class);
        ApiKey key = new ApiKey();
        key.setId("k1");
        key.setName("知识库问答助手");
        when(keyMapper.selectList(any())).thenReturn(List.of(key));
        when(statMapper.statuses(anyList(), any(LocalDate.class)))
                .thenReturn(List.of(Map.of("s", 200, "calls", 5), Map.of("s", 429, "calls", 7)));
        when(statMapper.denialReasons(anyList(), any(LocalDate.class)))
                .thenReturn(List.of(Map.of("r", "rate_limited:rate.chat", "calls", 6),
                        Map.of("r", "rate_limited:concurrency.run", "calls", 2),
                        Map.of("r", "scope_denied", "calls", 1)));
        when(statMapper.denials(anyList(), any(LocalDate.class)))
                .thenReturn(List.of(Map.of("d", "2026-12-31", "k", "k1", "e", "/v1/chat",
                        "r", "rate_limited:rate.chat", "calls", 7)));
        QuotaDenialStatsService svc = new QuotaDenialStatsService(keyMapper, statMapper);
        assertThat(svc.denied7d()).isEqualTo(7L);
        List<QuotaDenialSummaryVo> byDim = svc.deniedByDimension();
        assertThat(byDim).extracting(QuotaDenialSummaryVo::dimension)
                .containsExactly("rate.chat", "concurrency.run", "other");
        assertThat(byDim.get(0).count()).isEqualTo(6L);
        List<QuotaDenialVo> details = svc.denials(7);
        assertThat(details).singleElement().satisfies(v -> {
            assertThat(v.apiKeyName()).isEqualTo("知识库问答助手");
            assertThat(v.calls()).isEqualTo(7);
        });
    }

    @Test
    void denialOverviewFillsZeroDaysAndPicksTopDimensionAndSubject() {
        ApiKeyMapper keyMapper = mock(ApiKeyMapper.class);
        OpenApiCallStatMapper statMapper = mock(OpenApiCallStatMapper.class);
        ApiKey key = new ApiKey();
        key.setId("k1");
        key.setName("知识库问答助手");
        when(keyMapper.selectList(any())).thenReturn(List.of(key));
        String today = LocalDate.now().toString();
        when(statMapper.denials(anyList(), any(LocalDate.class)))
                .thenReturn(List.of(
                        Map.of("d", today, "k", "k1", "e", "/v1/retrieval",
                                "r", "rate_limited:rate.retrieval", "calls", 2),
                        Map.of("d", today, "k", "k1", "e", "/v1/chat/completions",
                                "r", "rate_limited:rate.chat", "calls", 5),
                        Map.of("d", today, "k", "k1", "e", "/v1/embeddings",
                                "r", "rate_limited:rate.embedding", "calls", 1)));
        QuotaDenialOverviewVo ov = new QuotaDenialStatsService(keyMapper, statMapper).overview(7);
        assertThat(ov.days()).isEqualTo(7);
        assertThat(ov.total()).isEqualTo(8L);
        assertThat(ov.today()).isEqualTo(8L);
        assertThat(ov.todayTopDimension()).isEqualTo("rate.chat");
        assertThat(ov.affectedSubjects()).isEqualTo(1);
        assertThat(ov.topSubjectName()).isEqualTo("知识库问答助手");
        assertThat(ov.topSubjectCalls()).isEqualTo(8L);
        assertThat(ov.daily()).hasSize(7);
        assertThat(ov.daily().get(6).day()).isEqualTo(today);
        assertThat(ov.daily().get(6).count()).isEqualTo(8L);
        assertThat(ov.daily().get(0).count()).isZero();
    }

    @Test
    void waitingRunsComputeMinutesAndKeepOldestFirst() {
        RunMapper runMapper = mock(RunMapper.class);
        LocalDateTime since = LocalDateTime.now().minusHours(30);
        QuotaSubjectLabelService labels = mock(QuotaSubjectLabelService.class);
        when(labels.resolve("user", "u1")).thenReturn(new QuotaSubjectLabelService.SubjectLabel("冒烟用户", null));
        when(runMapper.listWaitingRuns()).thenReturn(List.of(Map.of(
                "runId", "r1", "principalType", "user", "principalId", "u1",
                "sessionId", "s1", "waitingKind", "tool", "waitingSince", Timestamp.valueOf(since))));
        List<QuotaWaitingRunVo> rows = new QuotaWaitingRunService(runMapper, labels).waitingRuns();
        assertThat(rows).singleElement().satisfies(v -> {
            assertThat(v.runId()).isEqualTo("r1");
            assertThat(v.subjectId()).isEqualTo("u1");
            assertThat(v.subjectName()).isEqualTo("冒烟用户");
            assertThat(v.waitingMinutes()).isGreaterThanOrEqualTo(30 * 60 - 1);
        });
    }
}
