package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 引用批量替换请求。 */
@Data
@Schema(description = "引用批量替换请求")
public class ProviderReplaceRequest {
    @Schema(description = "目标供应商 ID（须已登记同名模型）")
    private String targetProviderId;
}
