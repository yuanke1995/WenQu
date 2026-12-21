package com.wenqu.ai.vo.tenant;

import io.swagger.v3.oas.annotations.media.Schema;

/** 开通邀请清单行。 */
@Schema(description = "开通邀请清单行（不返回 token 明文）")
public record TenantOpenInviteRowVo(
        @Schema(description = "邀请记录 ID")
        String id,
        @Schema(description = "token 前 8 位")
        String tokenPrefix,
        @Schema(description = "机构名称")
        String orgName,
        @Schema(description = "预填租户标识")
        String desiredId,
        @Schema(description = "联系人")
        String contactName,
        @Schema(description = "限定接受邮箱")
        String contactEmail,
        @Schema(description = "备注")
        String note,
        @Schema(description = "可用次数上限（0=不限）")
        int maxUses,
        @Schema(description = "已使用次数")
        int usedCount,
        @Schema(description = "过期时刻")
        String expiresAt,
        @Schema(description = "状态：active=可用 expired=已过期 exhausted=已用尽 revoked=已撤销")
        String status,
        @Schema(description = "接受后开通的租户标识（未接受为空串）")
        String openedTenant,
        @Schema(description = "创建时间")
        String createTime) {
}
