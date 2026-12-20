package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 接受开通邀请（免登录）请求。 */
@Data
@Schema(description = "接受开通邀请请求")
public class TenantOpenInviteAcceptRequest {
    @Schema(description = "邀请令牌（链接里的 token）")
    private String token;
    @Schema(description = "机构名称（空=用邀请预填）")
    private String orgName;
    @Schema(description = "租户标识（空=用邀请预填）")
    private String desiredId;
    @Schema(description = "联系人")
    private String contactName;
    @Schema(description = "邮箱（须与邀请限定邮箱一致）")
    private String email;
    @Schema(description = "首位管理员密码（≥6 位）")
    private String password;
}
