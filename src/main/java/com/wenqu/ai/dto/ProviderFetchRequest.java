package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 远程拉取模型列表请求。 */
@Data
@Schema(description = "远程拉取模型列表请求")
public class ProviderFetchRequest {
    @Schema(description = "供应商 ID（给了可用 **** 掩码 apiKey 复用库中真实密钥）")
    private String providerId;
    @Schema(description = "网关地址（providerId 为空时必填）")
    private String baseUrl;
    @Schema(description = "API Key（providerId 给了且传掩码时忽略）")
    private String apiKey;
}
