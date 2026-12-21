package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 设置本人通知邮箱请求。 */
@Schema(description = "更新成员邮箱请求")
@Data
public class UserEmailRequest  {
    @Schema(description = "邮箱（空=清除）")
    private String email;
}
