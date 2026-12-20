package com.wenqu.ai.vo.tenant;

/** 开通邀请公开预览。 */
public record TenantOpenInvitePreviewVo(
        String orgName,
        String desiredId,
        String contactName,
        String contactEmail,
        String note,
        String expiresAt) {
}
