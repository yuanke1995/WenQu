package com.wenqu.ai.vo.tenant;

import java.time.LocalDateTime;
import java.util.List;

/** 租户开通申请单行（管理端清单 / 驳回返回）。 */
public record TenantRequestRowVo(
        String id,
        String orgName,
        String desiredId,
        String contactName,
        String contactEmail,
        String purpose,
        String scale,
        String domain,
        boolean ssoRequested,
        List<TenantMaterialVo> materials,
        String resubmitOf,
        String status,
        String statusLabel,
        String openedTenant,
        String adminUid,
        String reviewer,
        String reviewNote,
        LocalDateTime createTime,
        LocalDateTime reviewedAt,
        LocalDateTime deliveredAt,
        long waitingHours) {
}
