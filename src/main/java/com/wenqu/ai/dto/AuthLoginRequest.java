package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 登录请求（identifier 为主，兼容旧 uid 字段）。 */
@Data
@Schema(description = "登录请求")
public class AuthLoginRequest {
    @Schema(description = "登录账号（uid；也兼容传 uid 字段）")
    private String identifier;
    @Schema(description = "登录账号（identifier 的兼容字段）")
    private String uid;
    @Schema(description = "密码")
    private String password;
}
