package com.wenqu.ai.vo.graph;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Map;

/** 修复搬迁文档图谱的结果（逐文档明细为动态块）。 */
@Schema(description = "修复搬迁文档图谱的结果")
public record GraphRepairVo(
        @Schema(description = "归属不一致的文档数")
        int docs,
        @Schema(description = "逐文档的迁移明细（动态结构）")
        List<Map<String, Object>> details) {
}
