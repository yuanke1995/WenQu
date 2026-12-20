package com.wenqu.ai.dto;
import lombok.Data;
/** 身份组映射规则新建/编辑请求。 */
@Data
public class IdentityMappingRequest {
    private Object providerId;
    private Object externalGroup;
    private Object roleCode;
    private Object departmentId;
    private Object priority;
}
