package com.wenqu.ai.vo.tenant;

/** 租户清单行（租户管理列表）。 */
public record TenantRowVo(
        String id,
        String name,
        int status,
        String contact,
        String note,
        String brandName,
        String brandLogo,
        String brandColor,
        String loginHint,
        String plan,
        String domain,
        String archiveTime,
        String archiveBy,
        long members,
        long tokensThisMonth,
        String createTime) {
}
