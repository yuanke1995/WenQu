package com.wenqu.ai.dto;
import lombok.Data;
/** 沙盒文件取回为产物请求。 */
@Data
public class SandboxDeliverFileRequest { private String sessionId; private String path; private String description; }
