package com.wenqu.ai.vo.project;

import io.swagger.v3.oas.annotations.media.Schema;

/** 工作区级记忆正文。 */
@Schema(description = "工作区级记忆正文（主根 .wenqu/MEMORY.md）")
public record WorkspaceMemoryVo(
        @Schema(description = "记忆正文（未设置/不可读为空串）") String content) {
}
