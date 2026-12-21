package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 插话队列条目立即发送请求。 */
@Schema(description = "修改排队中插话请求")
@Data
public class ChatSteerQueuedRequest  {
    @Schema(description = "会话 ID")
    private String sessionId;
}
