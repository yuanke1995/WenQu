package com.wenqu.ai.vo.tenant;

import io.swagger.v3.oas.annotations.media.Schema;

/** 接受开通邀请的结果。 */
@Schema(description = "接受开通邀请的结果")
public record TenantOpenInviteAcceptVo(
        @Schema(description = "开通出的租户标识")
        String tenantId,
        @Schema(description = "首位管理员登录账号")
        String adminUid,
        @Schema(description = "凭据邮件是否发出")
        boolean emailSent,
        @Schema(description = "给客户的说明（邮件未发出时提示记录账号）")
        String note) {
}
