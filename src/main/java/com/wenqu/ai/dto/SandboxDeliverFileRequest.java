package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 沙盒文件取回为产物请求。 */
@Schema(description = "把沙盒文件交付为产物的请求")
@Data
public class SandboxDeliverFileRequest  {
    @Schema(description = "会话 ID")
    private String sessionId;
    @Schema(description = "沙盒内相对路径")
    private String path;
    @Schema(description = "产物说明")
    private String description;
}
