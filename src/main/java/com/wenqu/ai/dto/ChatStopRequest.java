package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 停止本轮请求。 */
@Schema(description = "停止本轮请求")
@Data
public class ChatStopRequest  {
    @Schema(description = "要停止的会话 ID")
    private String sessionId;
}
