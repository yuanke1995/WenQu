package com.wenqu.ai.vo.tenant;

/** 租户详情视图（注册信息 + 品牌 + 用量 + 套餐上限）。 */
public record TenantDetailVo(
        String id,
        String name,
        int status,
        String contact,
        String note,
        String plan,
        String domain,
        boolean ssoRequested,
        String brandName,
        String brandLogo,
        String brandColor,
        String loginHint,
        String archiveTime,
        String archiveBy,
        String createTime,
        long members,
        long knowledgeBases,
        long documents,
        long sessions,
        long tokensThisMonth,
        String lastActive,
        TenantPlanLimitsVo limits) {
}
