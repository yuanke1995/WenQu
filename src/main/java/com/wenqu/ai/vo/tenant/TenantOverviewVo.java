package com.wenqu.ai.vo.tenant;

import io.swagger.v3.oas.annotations.media.Schema;

/** 平台租户概览指标。 */
@Schema(description = "平台租户概览指标")
public record TenantOverviewVo(
        @Schema(description = "租户总数")
        long total,
        @Schema(description = "启用中租户数")
        long active,
        @Schema(description = "已停用租户数")
        long suspended,
        @Schema(description = "已归档租户数")
        long archived,
        @Schema(description = "待审开通申请数")
        long pendingRequests,
        @Schema(description = "本月新增租户数")
        long newThisMonth,
        @Schema(description = "最久待审申请已等待小时数")
        long oldestPendingHours) {
}
