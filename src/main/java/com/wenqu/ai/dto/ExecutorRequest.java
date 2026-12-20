package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 执行器各端点请求体（按端点取所需字段：配对/确认/ack/pickDir/SSH 测试共用）。 */
@Data
@Schema(description = "本机执行器协议请求（字段按端点取用）")
public class ExecutorRequest {
    @Schema(description = "设备名称（执行器首次登记时上报）")
    private String name;
    @Schema(description = "操作系统标识")
    private String os;
    @Schema(description = "设备授权码（执行器轮询用）")
    private String deviceCode;
    @Schema(description = "用户输入的 6 位配对码")
    private String code;
    @Schema(description = "设备 ID")
    private String id;
    @Schema(description = "执行器 ID")
    private String executorId;
    @Schema(description = "SSH 别名")
    private String alias;
}
