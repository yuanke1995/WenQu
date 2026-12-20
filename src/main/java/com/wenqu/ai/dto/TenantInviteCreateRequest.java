package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 生成租户邀请请求。 */
@Data
@Schema(description = "生成租户邀请请求")
public class TenantInviteCreateRequest {
    @Schema(description = "预授予的角色码（逗号分隔；空=user）")
    private String roleIds;
    @Schema(description = "预置部门 ID（空=不指定）")
    private String deptId;
    @Schema(description = "限定邮箱（空=不限）")
    private String email;
    @Schema(description = "可用次数上限（0=不限，上限 1000）")
    private Integer maxUses;
    @Schema(description = "有效期天数（1~30，省略=7）")
    private Integer expireDays;
}
