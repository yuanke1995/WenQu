package com.wenqu.ai.vo.graph;

import io.swagger.v3.oas.annotations.media.Schema;

/** 图谱构建启动结果。 */
@Schema(description = "图谱构建启动结果")
public record GraphBuildVo(
        @Schema(description = "是否已提交构建（false=线程池拒绝）")
        boolean started,
        @Schema(description = "待抽取的文档数")
        int total) {
}
