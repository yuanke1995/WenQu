package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import java.util.List;
import java.util.Map;

/** 修改用户请求。 */
@Data
@Schema(description = "编辑成员请求")
public class UserUpdateRequest {
    @Schema(description = "显示昵称")
    private String username;
    @Schema(description = "部门 ID")
    private String departmentId;
    @Schema(description = "角色码清单")
    private List<Object> roles;
    @Schema(description = "状态：1=启用 0=禁用")
    private Object status;
    @Schema(description = "角色到期时刻（空=永久）")
    private Map<String, Object> roleExpires;
}
