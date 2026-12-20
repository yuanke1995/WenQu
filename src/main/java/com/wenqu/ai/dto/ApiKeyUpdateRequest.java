package com.wenqu.ai.dto;
import lombok.Data;
/** 编辑 API Key 名称与有效期请求。 */
@Data
public class ApiKeyUpdateRequest {
    private String name;
    private String expireAt;
}
