package com.wenqu.ai.vo.tenant;

/** 开通邀请清单行。 */
public record TenantOpenInviteRowVo(
        String id,
        String tokenPrefix,
        String orgName,
        String desiredId,
        String contactName,
        String contactEmail,
        String note,
        int maxUses,
        int usedCount,
        String expiresAt,
        String status,
        String openedTenant,
        String createTime) {
}
