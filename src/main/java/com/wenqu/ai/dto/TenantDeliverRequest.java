package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 重发凭据 / 重置首位管理员口令请求。 */
@Data
@Schema(description = "重发凭据请求")
public class TenantDeliverRequest {
    @Schema(description = "是否重置首位管理员口令（true=生成新口令并发送）")
    private Boolean resetPassword;
}
