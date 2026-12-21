package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 会话重命名请求。 */
@Schema(description = "会话重命名请求")
@Data
public class ChatSessionRenameRequest  {
    @Schema(description = "新标题（≤80 字）")
    private String title;
}
