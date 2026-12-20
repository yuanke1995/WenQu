package com.wenqu.ai.dto;

import lombok.Data;

/** 新建/更新供应商请求（apiKey 留空或 **** 掩码=不改已存密钥）。 */
@Data
public class ProviderSaveRequest {
    private String name;
    private String icon;
    private String baseUrl;
    private String apiKey;
    private String completionsPath;
    private String embeddingsPath;
    private String apiType;
    private Boolean enabled;
    private String remark;
    private Object sortOrder;
}
