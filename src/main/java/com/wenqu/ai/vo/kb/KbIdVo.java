package com.wenqu.ai.vo.kb;

import io.swagger.v3.oas.annotations.media.Schema;

/** 知识库删除结果（只带 id）。 */
@Schema(description = "知识库删除结果（只带 id）")
public record KbIdVo(
        @Schema(description = "被删除的知识库 ID")
        String id) {
}
