package com.wenqu.ai.vo.tenant;

/** 批准开通申请的结果（初始口令只出现一次）。 */
public record TenantApproveResultVo(
        String tenantId,
        String adminUid,
        String password,
        String tenantName,
        String adminName,
        boolean emailSent,
        String email,
        String note) {
}
