package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 手动压缩上下文请求。 */
@Schema(description = "手动压缩会话上下文请求")
@Data
public class ChatSessionCompactRequest  {
    @Schema(description = "压缩指令（空=用默认摘要提示词）")
    private String instruction;
}
