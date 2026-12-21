package com.wenqu.ai.vo.kb;

import io.swagger.v3.oas.annotations.media.Schema;

/** 归档/恢复结果。 */
@Schema(description = "知识库归档/恢复结果")
public record KbArchiveVo(
        @Schema(description = "知识库 ID")
        String id,
        @Schema(description = "归档状态：1=已归档 0=已恢复")
        int archived,
        @Schema(description = "归档时从智能体绑定中摘除的数量（恢复时为 0）")
        int detachedAgents) {
}
