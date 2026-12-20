package com.wenqu.ai.dto;
import lombok.Data;
/** 签发 API Key 请求。 */
@Data
public class ApiKeyCreateRequest {
    private Object name;
    private Object expireAt;
    private Object scopes;
}
