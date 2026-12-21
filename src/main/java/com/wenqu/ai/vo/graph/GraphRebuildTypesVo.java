package com.wenqu.ai.vo.graph;

import io.swagger.v3.oas.annotations.media.Schema;

/** 补全实体类型：构建启动结果 + 清空的抽取账本条数。 */
@Schema(description = "补全实体类型的结果")
public record GraphRebuildTypesVo(
        @Schema(description = "是否已提交重建")
        boolean started,
        @Schema(description = "待重建的文档数")
        int total,
        @Schema(description = "清空的抽取账本条数")
        int clearedLedger) {
}
