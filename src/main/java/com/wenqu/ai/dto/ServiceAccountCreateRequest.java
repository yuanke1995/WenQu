package com.wenqu.ai.dto;
import lombok.Data;
/** 创建服务账号请求。 */
@Data
public class ServiceAccountCreateRequest {
    private Object name;
    private Object description;
    private Object roles;
    private Object expireAt;
}
