package com.wenqu.ai.vo.artifact;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 批量删除产物的结果。 */
@Schema(description = "批量删除产物的结果")
public record ArtifactDeleteBatchVo(
        @Schema(description = "成功删除的条数") int deleted,
        @Schema(description = "被跳过的产物 ID（不存在/已删/无权）") List<String> skipped) {
}
