package com.wenqu.ai.dto;

import lombok.Data;

/** 租户开通申请（免登录公开入口）。 */
@Data
public class TenantApplyRequest {
    private String orgName;
    private String desiredId;
    private String contactName;
    private String contactEmail;
    private String purpose;
    private String scale;
    private String domain;
    private Integer ssoRequested;
    private String materials;
    private String resubmitOf;
}
