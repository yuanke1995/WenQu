package com.wenqu.ai.vo.tenant;

/** 开通邀请 / 租户邀请的创建结果（明文 token 只出现一次）。 */
public record TenantInviteLinkVo(
        String id,
        String path,
        String tokenPrefix,
        String expiresAt,
        int maxUses) {
}
