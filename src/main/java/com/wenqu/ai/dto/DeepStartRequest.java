package com.wenqu.ai.dto;
import lombok.Data;
/** 开始深度执行请求。 */
@Data
public class DeepStartRequest { private String sessionId; private String agentId; private String objective; }
