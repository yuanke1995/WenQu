package com.wenqu.ai.dto;
import lombok.Data;
/** 沙盒脚本回调工具调用请求。 */
@Data
public class SandboxToolCallRequest {
    private Object tool;
    private Object args;
}
