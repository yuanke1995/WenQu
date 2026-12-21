package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 创建服务账号请求。 */
@Data
@Schema(description = "创建服务账号请求")
public class ServiceAccountCreateRequest {
    @Schema(description = "账号名称")
    private Object name;
    @Schema(description = "用途说明")
    private Object description;
    @Schema(description = "授予的角色码清单")
    private Object roles;
    @Schema(description = "过期时刻（空=永不过期）")
    private Object expireAt;
}
