package com.wenqu.ai.dto;
import lombok.Data;
/** 首次初始化管理员请求。 */
@Data
public class AuthInitializeRequest {
    private String uid;
    private String username;
    private String password;
}
