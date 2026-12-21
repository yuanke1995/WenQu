package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 身份组映射规则新建/编辑请求。 */
@Data
@Schema(description = "身份映射（组→角色/部门）请求")
public class IdentityMappingRequest {
    @Schema(description = "认证源 ID")
    private Object providerId;
    @Schema(description = "外部系统组名")
    private Object externalGroup;
    @Schema(description = "映射到的角色码")
    private Object roleCode;
    @Schema(description = "映射到的部门 ID")
    private Object departmentId;
    @Schema(description = "优先级（小在前）")
    private Object priority;
}
