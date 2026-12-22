package com.wenqu.ai.vo.graph;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 实体摘要（详情/邻域中心）。 */
@Schema(description = "实体摘要（详情/邻域中心）")
public record GraphEntityVo(
        @Schema(description = "实体 ID")
        String id,
        @Schema(description = "实体名")
        String name,
        @Schema(description = "实体类型（未标注为「其他」）")
        String type,
        @Schema(description = "别名清单")
        List<String> aliases,
        @Schema(description = "提及次数（抽取时累计）")
        Integer mentionCount) {
}
