package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 沙盒内执行代码请求。 */
@Schema(description = "沙盒内运行代码请求")
@Data
public class SandboxRunRequest  {
    @Schema(description = "会话 ID")
    private String sessionId;
    @Schema(description = "语言（如 python/bash）")
    private String language;
    @Schema(description = "要运行的代码")
    private String code;
    @Schema(description = "超时毫秒（空=用默认）")
    private Object timeout;
}
