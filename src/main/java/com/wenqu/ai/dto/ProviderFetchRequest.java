package com.wenqu.ai.dto;

import lombok.Data;

/** 远程拉取模型列表请求。 */
@Data
public class ProviderFetchRequest {
    private String providerId;
    private String baseUrl;
    private String apiKey;
}
