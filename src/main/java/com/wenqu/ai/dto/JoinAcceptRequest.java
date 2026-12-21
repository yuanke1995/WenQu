package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 接受租户邀请并注册请求。 */
@Data
@Schema(description = "接受租户邀请请求")
public class JoinAcceptRequest {
    @Schema(description = "登录账号")
    private String uid;
    @Schema(description = "显示昵称")
    private String username;
    @Schema(description = "密码（须符合平台密码策略）")
    private String password;
    @Schema(description = "邮箱（邀请限定邮箱时须一致）")
    private String email;
}
