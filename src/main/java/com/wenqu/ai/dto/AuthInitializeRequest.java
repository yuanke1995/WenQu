package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 首次初始化管理员请求。 */
@Data
@Schema(description = "首次运行初始化管理员请求")
public class AuthInitializeRequest {
    @Schema(description = "登录账号")
    private String uid;
    @Schema(description = "显示昵称")
    private String username;
    @Schema(description = "初始密码（须符合平台密码策略）")
    private String password;
}
