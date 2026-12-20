package com.wenqu.ai.dto;

import lombok.Data;

/** 接受开通邀请（免登录）请求。 */
@Data
public class TenantOpenInviteAcceptRequest {
    private String token;
    private String orgName;
    private String desiredId;
    private String contactName;
    private String email;
    private String password;
}
