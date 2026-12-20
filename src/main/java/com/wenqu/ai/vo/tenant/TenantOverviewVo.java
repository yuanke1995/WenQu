package com.wenqu.ai.vo.tenant;

/** 平台租户概览指标。 */
public record TenantOverviewVo(
        long total,
        long active,
        long suspended,
        long archived,
        long pendingRequests,
        long newThisMonth,
        long oldestPendingHours) {
}
