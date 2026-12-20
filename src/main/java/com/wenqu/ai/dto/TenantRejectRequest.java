package com.wenqu.ai.dto;

import lombok.Data;

/** 驳回开通申请请求。 */
@Data
public class TenantRejectRequest {
    private String note;
}
