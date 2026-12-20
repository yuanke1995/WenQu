package com.wenqu.ai.vo.tenant;

/** 租户用量视图。 */
public record TenantUsageVo(
        long members,
        long knowledgeBases,
        long documents,
        long sessions,
        long tokensThisMonth,
        String lastActive,
        String plan,
        TenantPlanLimitsVo limits) {
}
