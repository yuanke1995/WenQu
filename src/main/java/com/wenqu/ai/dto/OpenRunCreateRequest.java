package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 开放运行创建请求。 */
@Data
@Schema(description = "创建一次智能体运行请求")
public class OpenRunCreateRequest {
    @Schema(description = "本轮问题（必填）")
    private Object question;
    @Schema(description = "复用的会话 ID（空=新建临时会话）")
    private Object sessionId;
}
