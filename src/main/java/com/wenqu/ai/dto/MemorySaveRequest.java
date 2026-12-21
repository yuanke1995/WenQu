package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 保存 MEMORY.md 请求。 */
@Schema(description = "保存个人记忆请求")
@Data
public class MemorySaveRequest  {
    @Schema(description = "记忆正文（Markdown）")
    private String content;
}
