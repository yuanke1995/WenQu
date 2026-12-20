package com.wenqu.ai.dto;
import lombok.Data;
/** 沙盒内执行代码请求。 */
@Data
public class SandboxRunRequest { private String sessionId; private String language; private String code; private Object timeout; }
