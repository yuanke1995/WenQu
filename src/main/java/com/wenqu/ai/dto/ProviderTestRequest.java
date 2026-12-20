package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 供应商连通性测试请求。 */
@Data
@Schema(description = "供应商连通性测试请求（先测后存）")
public class ProviderTestRequest {
    @Schema(description = "供应商 ID（给了可用掩码 apiKey 复用库中真实密钥）")
    private String providerId;
    @Schema(description = "模型类型，决定探测方式：chat/vision/omni/embedding/rerank/audio")
    private String modelType;
    @Schema(description = "网关地址")
    private String baseUrl;
    @Schema(description = "API Key（掩码时复用库中密钥）")
    private String apiKey;
    @Schema(description = "模型 ID")
    private String model;
    @Schema(description = "聊天补全路径覆盖")
    private String completionsPath;
}
