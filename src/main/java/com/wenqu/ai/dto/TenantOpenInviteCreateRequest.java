package com.wenqu.ai.dto;

import lombok.Data;

/** 生成开通邀请请求。 */
@Data
public class TenantOpenInviteCreateRequest {
    private String orgName;
    private String desiredId;
    private String contactName;
    private String contactEmail;
    private String note;
    private Integer maxUses;
    private Integer expireDays;
}
