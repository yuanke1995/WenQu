package com.wenqu.ai.dto;
import lombok.Data;
/** 登录请求（identifier 为主，兼容旧 uid 字段）。 */
@Data
public class AuthLoginRequest {
    private String identifier;
    private String uid;
    private String password;
}
