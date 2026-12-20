package com.wenqu.ai.vo.tenant;

import java.util.List;

/** 驳回后重新申请预填视图。 */
public record TenantResubmitPreviewVo(
        String id,
        String orgName,
        String desiredId,
        String status,
        String contactName,
        String contactEmail,
        String purpose,
        String scale,
        String domain,
        Integer ssoRequested,
        List<TenantMaterialVo> materials,
        String reviewNote) {
}
