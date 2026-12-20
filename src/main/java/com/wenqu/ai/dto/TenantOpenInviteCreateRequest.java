package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 生成开通邀请请求。 */
@Data
@Schema(description = "生成开通邀请请求")
public class TenantOpenInviteCreateRequest {
    @Schema(description = "机构名称")
    private String orgName;
    @Schema(description = "预填租户标识（空=客户自填）")
    private String desiredId;
    @Schema(description = "联系人")
    private String contactName;
    @Schema(description = "联系邮箱（必填，客户凭它接受邀请）")
    private String contactEmail;
    @Schema(description = "备注")
    private String note;
    @Schema(description = "可用次数上限（0=不限，上限 100）")
    private Integer maxUses;
    @Schema(description = "有效期天数（1~30，省略=7）")
    private Integer expireDays;
}
