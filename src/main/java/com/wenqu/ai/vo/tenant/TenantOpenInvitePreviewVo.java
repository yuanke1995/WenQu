package com.wenqu.ai.vo.tenant;

import io.swagger.v3.oas.annotations.media.Schema;

/** 开通邀请公开预览。 */
@Schema(description = "开通邀请公开预览（只回预填信息，不含 token）")
public record TenantOpenInvitePreviewVo(
        @Schema(description = "预填机构名称")
        String orgName,
        @Schema(description = "预填租户标识")
        String desiredId,
        @Schema(description = "预填联系人")
        String contactName,
        @Schema(description = "限定接受邮箱")
        String contactEmail,
        @Schema(description = "备注")
        String note,
        @Schema(description = "过期时刻")
        String expiresAt) {
}
