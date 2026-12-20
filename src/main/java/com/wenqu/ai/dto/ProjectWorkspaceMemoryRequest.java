package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 保存工作区记忆请求。 */
@Data
@Schema(description = "保存工作区记忆请求")
public class ProjectWorkspaceMemoryRequest {
    @Schema(description = "记忆正文（Markdown）")
    private String content;
}
