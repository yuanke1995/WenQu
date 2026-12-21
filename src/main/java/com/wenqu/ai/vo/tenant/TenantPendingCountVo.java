package com.wenqu.ai.vo.tenant;

import io.swagger.v3.oas.annotations.media.Schema;

/** 待审开通申请数量。 */
@Schema(description = "待审开通申请数量")
public record TenantPendingCountVo(
        @Schema(description = "待审申请条数（非平台级管理员恒为 0）")
        long count) {
}
