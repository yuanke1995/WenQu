package com.wenqu.ai.vo.protocol;

import io.swagger.v3.oas.annotations.media.Schema;

/** SCIM 认证方式声明。 */
@Schema(description = "SCIM 认证方式声明。")
public record ScimAuthSchemeVo(
        @Schema(description = "类型")
        String type,
        @Schema(description = "名称")
        String name,
        @Schema(description = "描述")
        String description
) {
}
