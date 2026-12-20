package com.wenqu.ai.dto;
import lombok.Data;
/** 修改本人密码请求。 */
@Data
public class AuthChangePasswordRequest {
    private String oldPassword;
    private String newPassword;
}
