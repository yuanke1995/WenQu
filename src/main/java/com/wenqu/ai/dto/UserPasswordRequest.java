package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 重置密码请求。 */
@Schema(description = "重置成员密码请求")
@Data
public class UserPasswordRequest  {
    @Schema(description = "新密码（须符合平台密码策略）")
    private String password;
}
