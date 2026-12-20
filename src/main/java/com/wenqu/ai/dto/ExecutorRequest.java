package com.wenqu.ai.dto;

import lombok.Data;

/** 执行器各端点请求体（按端点取所需字段：配对/确认/ack/pickDir/SSH 测试共用）。 */
@Data
public class ExecutorRequest {
    private String name;
    private String os;
    private String deviceCode;
    private String code;
    private String id;
    private String executorId;
    private String alias;
}
