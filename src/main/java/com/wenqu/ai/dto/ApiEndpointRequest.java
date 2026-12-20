package com.wenqu.ai.dto;
import lombok.Data;
/** 接口清单手工登记/编辑请求。 */
@Data
public class ApiEndpointRequest {
    private Object method;
    private Object path;
    private Object name;
    private Object module;
    private Object menuIds;
}
