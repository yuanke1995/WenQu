package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 驳回开通申请请求。 */
@Data
@Schema(description = "驳回开通申请请求")
public class TenantRejectRequest {
    @Schema(description = "驳回原因（会发给申请人）")
    private String note;
}
