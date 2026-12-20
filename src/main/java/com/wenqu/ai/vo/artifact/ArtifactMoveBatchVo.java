package com.wenqu.ai.vo.artifact;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 批量移动产物到同一工作区的结果。 */
@Schema(description = "批量移动产物的结果")
public record ArtifactMoveBatchVo(
        @Schema(description = "成功移动的条数") int moved,
        @Schema(description = "被跳过的产物 ID（不存在/已删/无权）") List<String> skipped) {
}
