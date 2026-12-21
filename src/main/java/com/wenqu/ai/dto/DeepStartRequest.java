package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 开始深度执行请求。 */
@Schema(description = "开始深度执行请求")
@Data
public class DeepStartRequest  {
    @Schema(description = "会话 ID")
    private String sessionId;
    @Schema(description = "使用的智能体 ID（空=默认智能体）")
    private String agentId;
    @Schema(description = "目标描述")
    private String objective;
}
