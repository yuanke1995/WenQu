package com.wenqu.ai.vo.tenant;

/** 租户邀请清单行（不返回 token 明文）。 */
public record TenantInviteRowVo(
        String id,
        String tokenPrefix,
        String roleIds,
        String deptId,
        String email,
        int maxUses,
        int usedCount,
        String expiresAt,
        String status,
        String createdBy,
        String createTime) {
}
