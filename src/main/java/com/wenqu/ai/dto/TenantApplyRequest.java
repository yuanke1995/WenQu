package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 租户开通申请（免登录公开入口）。 */
@Data
@Schema(description = "租户开通申请请求（公开入口）")
public class TenantApplyRequest {
    @Schema(description = "机构名称（必填，≤80 字）")
    private String orgName;
    @Schema(description = "期望的租户标识（可空，留空由平台管理员定）")
    private String desiredId;
    @Schema(description = "联系人姓名（≤60 字）")
    private String contactName;
    @Schema(description = "联系邮箱（必填，开通结果与凭据发到这里）")
    private String contactEmail;
    @Schema(description = "用途说明（必填，≤500 字，审批依据）")
    private String purpose;
    @Schema(description = "团队规模：1-50 / 51-200 / 201-1000 / 1000+")
    private String scale;
    @Schema(description = "企业域名（用于自动开通白名单匹配）")
    private String domain;
    @Schema(description = "是否需要单点登录：1=需要 0=不需要")
    private Integer ssoRequested;
    @Schema(description = "申请材料 JSON 数组（仅接受本站上传通道产生的 path）")
    private String materials;
    @Schema(description = "重提时指向原被驳回的申请单 ID")
    private String resubmitOf;
}
