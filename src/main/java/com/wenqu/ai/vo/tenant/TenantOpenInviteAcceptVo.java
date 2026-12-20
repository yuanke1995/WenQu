package com.wenqu.ai.vo.tenant;

/** 接受开通邀请的结果。 */
public record TenantOpenInviteAcceptVo(String tenantId, String adminUid, boolean emailSent, String note) {
}
