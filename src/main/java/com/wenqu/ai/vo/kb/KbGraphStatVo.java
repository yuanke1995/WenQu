package com.wenqu.ai.vo.kb;

import io.swagger.v3.oas.annotations.media.Schema;

/** 概览行里的图谱统计。 */
@Schema(description = "知识库图谱统计")
public record KbGraphStatVo(
        @Schema(description = "实体数")
        long entities,
        @Schema(description = "三元组数")
        long triples,
        @Schema(description = "是否正在构建")
        boolean building) {
}
