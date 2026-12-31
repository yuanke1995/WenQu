package com.wenqu.ai.quota;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.mapper.QuotaCounterMapper;
import com.wenqu.ai.run.RunPrincipal;

/** 配额计数行：占位 / 释放 / 挂起 / 子轮 / 不限。 */
class QuotaCounterServiceTest {

    private final QuotaCounterMapper mapper = mock(QuotaCounterMapper.class);
    private final QuotaPolicyResolver resolver = mock(QuotaPolicyResolver.class);
    private QuotaCounterService counters;

    @BeforeEach
    void setUp() {
        counters = new QuotaCounterService(mapper, resolver);
        when(resolver.platformRunLimit(any(), any())).thenAnswer(inv -> {
            String type = inv.getArgument(1);
            return switch (type) {
                case "tenant" -> 512;
                case "api_key" -> 64;
                case "share" -> 64;
                case "system" -> 16;
                default -> 8;
            };
        });
        when(resolver.effectiveRun(any(), any(), any(), any(), anyInt())).thenAnswer(inv -> {
            String type = inv.getArgument(1);
            String id = inv.getArgument(2);
            int platform = inv.getArgument(4);
            if ("api_key".equals(type) && "k1".equals(id)) {
                return new QuotaPolicyResolver.Effective(16, 0, QuotaPolicyResolver.SOURCE_SUBJECT);
            }
            return new QuotaPolicyResolver.Effective(platform, 0, QuotaPolicyResolver.SOURCE_PLATFORM);
        });
        when(resolver.childMaxPerParent()).thenReturn(8);
    }

    @Test
    void acquireTopLevelReservesTenantAndSubject() {
        when(mapper.tryIncrement("t1", "tenant", "t1", QuotaDimension.CONCURRENCY_RUN, 512)).thenReturn(1);
        when(mapper.tryIncrement("t1", "user", "u1", QuotaDimension.CONCURRENCY_RUN, 8)).thenReturn(1);
        assertThat(counters.acquireRun("t1", RunPrincipal.user("u1"), null)).isTrue();
    }

    @Test
    void subjectLimitComesFromPolicyOverride() {
        when(mapper.tryIncrement("t1", "tenant", "t1", QuotaDimension.CONCURRENCY_RUN, 512)).thenReturn(1);
        when(mapper.tryIncrement("t1", "api_key", "k1", QuotaDimension.CONCURRENCY_RUN, 16)).thenReturn(1);
        assertThat(counters.acquireRun("t1", RunPrincipal.apiKey("k1"), null)).isTrue();
        verify(mapper).tryIncrement("t1", "api_key", "k1", QuotaDimension.CONCURRENCY_RUN, 16);
    }

    @Test
    void subjectFailureReleasesTenantSlot() {
        when(mapper.tryIncrement("t1", "tenant", "t1", QuotaDimension.CONCURRENCY_RUN, 512)).thenReturn(1);
        when(mapper.tryIncrement("t1", "user", "u1", QuotaDimension.CONCURRENCY_RUN, 8)).thenReturn(0);
        assertThat(counters.acquireRun("t1", RunPrincipal.user("u1"), null)).isFalse();
        verify(mapper).release("t1", "tenant", "t1", QuotaDimension.CONCURRENCY_RUN);
    }

    @Test
    void tenantFailureShortCircuits() {
        when(mapper.tryIncrement("t1", "tenant", "t1", QuotaDimension.CONCURRENCY_RUN, 512)).thenReturn(0);
        assertThat(counters.acquireRun("t1", RunPrincipal.user("u1"), null)).isFalse();
        verify(mapper, never()).tryIncrement(eq("t1"), eq("user"), any(), any(), anyInt());
    }

    @Test
    void childRunReservesParentBucketNotSubject() {
        when(mapper.tryIncrement("t1", "tenant", "t1", QuotaDimension.CONCURRENCY_RUN, 512)).thenReturn(1);
        when(mapper.tryIncrement("t1", "parent_run", "p1", QuotaDimension.CONCURRENCY_CHILD, 8)).thenReturn(1);
        assertThat(counters.acquireRun("t1", RunPrincipal.user("u1"), "p1")).isTrue();
        verify(mapper, never()).tryIncrement(eq("t1"), eq("user"), any(), any(), anyInt());
    }

    @Test
    void releaseRunMatchesTopLevelShape() {
        counters.releaseRun("t1", RunPrincipal.apiKey("k1"), null);
        verify(mapper).release("t1", "tenant", "t1", QuotaDimension.CONCURRENCY_RUN);
        verify(mapper).release("t1", "api_key", "k1", QuotaDimension.CONCURRENCY_RUN);
    }

    @Test
    void releaseChildOnlyReleasesParentBucket() {
        counters.releaseRun("t1", RunPrincipal.user("u1"), "p1");
        verify(mapper).release("t1", "tenant", "t1", QuotaDimension.CONCURRENCY_RUN);
        verify(mapper).release("t1", "parent_run", "p1", QuotaDimension.CONCURRENCY_CHILD);
        verify(mapper, never()).release(eq("t1"), eq("user"), any(), any());
    }

    @Test
    void suspendedQueueHasOwnGate() {
        when(mapper.tryIncrement("t1", "tenant", "t1", QuotaDimension.SUSPENDED_RUN, 512)).thenReturn(0);
        assertThat(counters.acquireSuspended("t1", RunPrincipal.user("u1"))).isFalse();
        verify(mapper, never()).tryIncrement(eq("t1"), eq("user"), any(), any(), anyInt());
    }

    @Test
    void suspendedSubjectFailureReleasesTenantSlot() {
        when(mapper.tryIncrement("t1", "tenant", "t1", QuotaDimension.SUSPENDED_RUN, 512)).thenReturn(1);
        when(mapper.tryIncrement("t1", "user", "u1", QuotaDimension.SUSPENDED_RUN, 8)).thenReturn(0);
        assertThat(counters.acquireSuspended("t1", RunPrincipal.user("u1"))).isFalse();
        verify(mapper).release("t1", "tenant", "t1", QuotaDimension.SUSPENDED_RUN);
    }

    @Test
    void zeroLimitStillCounts() {
        when(mapper.tryIncrement("t1", "tenant", "t1", QuotaDimension.CONCURRENCY_RUN, 512)).thenReturn(1);
        when(resolver.effectiveRun(any(), eq("user"), eq("u1"), eq("t1"), anyInt()))
                .thenReturn(new QuotaPolicyResolver.Effective(0, 0, QuotaPolicyResolver.SOURCE_SUBJECT));
        assertThat(counters.acquireRun("t1", RunPrincipal.user("u1"), null)).isTrue();
        verify(mapper).increment("t1", "user", "u1", QuotaDimension.CONCURRENCY_RUN);
        verify(mapper, never()).tryIncrement(eq("t1"), eq("user"), any(), any(), anyInt());
    }

    @Test
    void workflowAcquireReservesTenantAndSubject() {
        when(mapper.tryIncrement("t1", "tenant", "t1", QuotaDimension.CONCURRENCY_WORKFLOW, 512)).thenReturn(1);
        when(mapper.tryIncrement("t1", "api_key", "k2", QuotaDimension.CONCURRENCY_WORKFLOW, 64)).thenReturn(1);
        assertThat(counters.acquireWorkflow("t1", "u1", "k2")).isTrue();
        verify(mapper).tryIncrement("t1", "api_key", "k2", QuotaDimension.CONCURRENCY_WORKFLOW, 64);
        counters.releaseWorkflow("t1", "u1", "k2");
        verify(mapper).release("t1", "tenant", "t1", QuotaDimension.CONCURRENCY_WORKFLOW);
        verify(mapper).release("t1", "api_key", "k2", QuotaDimension.CONCURRENCY_WORKFLOW);
    }

    @Test
    void workflowSubjectFailureReleasesTenantSlot() {
        when(mapper.tryIncrement("t1", "tenant", "t1", QuotaDimension.CONCURRENCY_WORKFLOW, 512)).thenReturn(1);
        when(mapper.tryIncrement("t1", "user", "u1", QuotaDimension.CONCURRENCY_WORKFLOW, 8)).thenReturn(0);
        assertThat(counters.acquireWorkflow("t1", "u1", null)).isFalse();
        verify(mapper).release("t1", "tenant", "t1", QuotaDimension.CONCURRENCY_WORKFLOW);
    }

    @Test
    void reacquireDoesNotCheckLimit() {
        counters.reacquireRun("t1", RunPrincipal.user("u1"), null);
        verify(mapper).increment("t1", "tenant", "t1", QuotaDimension.CONCURRENCY_RUN);
        verify(mapper).increment("t1", "user", "u1", QuotaDimension.CONCURRENCY_RUN);
        verify(mapper, never()).tryIncrement(any(), any(), any(), any(), anyInt());
    }
}
