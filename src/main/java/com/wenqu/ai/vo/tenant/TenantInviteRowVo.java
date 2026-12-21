package com.wenqu.ai.vo.tenant;

import io.swagger.v3.oas.annotations.media.Schema;

/** 租户邀请清单行（不返回 token 明文）。 */
@Schema(description = "租户邀请清单行（不返回 token 明文）")
public record TenantInviteRowVo(
        @Schema(description = "邀请记录 ID")
        String id,
        @Schema(description = "token 前 8 位")
        String tokenPrefix,
        @Schema(description = "预授予的角色码（逗号分隔）")
        String roleIds,
        @Schema(description = "预置部门 ID（空=不指定）")
        String deptId,
        @Schema(description = "限定邮箱（空=不限）")
        String email,
        @Schema(description = "可用次数上限（0=不限）")
        int maxUses,
        @Schema(description = "已使用次数")
        int usedCount,
        @Schema(description = "过期时刻")
        String expiresAt,
        @Schema(description = "状态：active=可用 expired=已过期 exhausted=已用尽 revoked=已撤销")
        String status,
        @Schema(description = "创建人 uid")
        String createdBy,
        @Schema(description = "创建时间")
        String createTime) {
}
