package com.wenqu.ai.dto;

import lombok.Data;

/** 重发凭据 / 重置首位管理员口令请求。 */
@Data
public class TenantDeliverRequest {
    private Boolean resetPassword;
}
