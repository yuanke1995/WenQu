package com.wenqu.ai.dto;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 新建用户请求。 */
@Data
@Schema(description = "新建成员请求")
public class UserCreateRequest {
    @Schema(description = "登录账号（唯一）")
    private String uid;
    @Schema(description = "显示昵称")
    private String username;
    @Schema(description = "初始密码")
    private String password;
    @Schema(description = "部门 ID")
    private String departmentId;
    @Schema(description = "角色码清单（空=user）")
    private List<Object> roles;
}
