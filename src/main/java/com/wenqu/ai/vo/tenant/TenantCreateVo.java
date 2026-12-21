package com.wenqu.ai.vo.tenant;

import io.swagger.v3.oas.annotations.media.Schema;

/** 开通租户返回结果。 */
@Schema(description = "开通租户结果")
public record TenantCreateVo(
        @Schema(description = "新建租户标识")
        String id) {
}
