package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 供应商启停请求。 */
@Data
@Schema(description = "供应商启停请求")
public class ProviderEnabledRequest {
    @Schema(description = "是否启用：true=启用 false=停用")
    private Boolean enabled;
}
