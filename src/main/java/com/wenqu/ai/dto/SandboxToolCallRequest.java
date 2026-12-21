package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 沙盒脚本回调工具调用请求。 */
@Data
@Schema(description = "沙盒工具回调请求")
public class SandboxToolCallRequest {
    @Schema(description = "工具名")
    private Object tool;
    @Schema(description = "工具入参（JSON 对象）")
    private Object args;
}
