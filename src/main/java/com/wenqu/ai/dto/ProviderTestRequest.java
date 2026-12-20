package com.wenqu.ai.dto;

import lombok.Data;

/** 供应商连通性测试请求。 */
@Data
public class ProviderTestRequest {
    private String providerId;
    private String modelType;
    private String baseUrl;
    private String apiKey;
    private String model;
    private String completionsPath;
}
