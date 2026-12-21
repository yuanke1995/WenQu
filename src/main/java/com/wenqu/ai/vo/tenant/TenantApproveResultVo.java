package com.wenqu.ai.vo.tenant;

import io.swagger.v3.oas.annotations.media.Schema;

/** 批准开通申请的结果（初始口令只出现一次）。 */
@Schema(description = "批准开通申请的结果（初始口令只出现一次）")
public record TenantApproveResultVo(
        @Schema(description = "开通出的租户标识")
        String tenantId,
        @Schema(description = "首位管理员登录账号（<租户>-admin）")
        String adminUid,
        @Schema(description = "初始口令明文，仅本次返回，库里只存哈希")
        String password,
        @Schema(description = "租户显示名")
        String tenantName,
        @Schema(description = "管理员显示名")
        String adminName,
        @Schema(description = "凭据邮件是否发出")
        boolean emailSent,
        @Schema(description = "申请人邮箱")
        String email,
        @Schema(description = "交付说明（邮件未发出时提示手工转交）")
        String note) {
}
