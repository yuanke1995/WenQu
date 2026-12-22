package com.wenqu.ai.vo.tenant;

import java.time.LocalDateTime;
import io.swagger.v3.oas.annotations.media.Schema;

/** 开通申请进度公开视图（按编号 + 邮箱查询）。 */
@Schema(description = "开通申请进度公开视图（按编号 + 邮箱查询）")
public record TenantRequestStatusVo(
        @Schema(description = "申请单 ID")
        String id,
        @Schema(description = "机构名称")
        String orgName,
        @Schema(description = "申请人期望的租户标识")
        String desiredId,
        @Schema(description = "状态：pending=待审 approved=已开通 rejected=已驳回")
        String status,
        @Schema(description = "状态中文文案")
        String statusLabel,
        @Schema(description = "审批说明 / 驳回原因")
        String reviewNote,
        @Schema(description = "批准后开通的租户标识")
        String openedTenant,
        @Schema(description = "提交时间")
        LocalDateTime createTime,
        @Schema(description = "审批时刻")
        LocalDateTime reviewedAt,
        @Schema(description = "凭据送达时刻")
        LocalDateTime deliveredAt) {
}
