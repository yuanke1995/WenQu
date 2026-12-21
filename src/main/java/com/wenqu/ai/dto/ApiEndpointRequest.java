package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 接口清单手工登记/编辑请求。 */
@Data
@Schema(description = "接口授权点更新请求")
public class ApiEndpointRequest {
    @Schema(description = "HTTP 方法")
    private Object method;
    @Schema(description = "接口路径")
    private Object path;
    @Schema(description = "接口名称")
    private Object name;
    @Schema(description = "所属模块")
    private Object module;
    @Schema(description = "归属的菜单 ID 清单（决定哪些角色能看到该授权点）")
    private Object menuIds;
}
