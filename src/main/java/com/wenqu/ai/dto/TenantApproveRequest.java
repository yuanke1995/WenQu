package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 批准开通申请请求。 */
@Data
@Schema(description = "批准开通申请请求")
public class TenantApproveRequest {
    @Schema(description = "最终确定的租户标识（申请未填时必填）")
    private String tenantId;
}
