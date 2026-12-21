package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 修改本人密码请求。 */
@Data
@Schema(description = "修改本人密码请求")
public class AuthChangePasswordRequest {
    @Schema(description = "当前密码")
    private String oldPassword;
    @Schema(description = "新密码（须符合平台密码策略）")
    private String newPassword;
}
