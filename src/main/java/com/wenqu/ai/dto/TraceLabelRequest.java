package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 采样池标注并回流评测集请求。 */
@Data
@Schema(description = "Trace 样本回流评测集请求")
public class TraceLabelRequest {
    @Schema(description = "期望命中的知识块 ID 清单（至少 1 个）")
    private Object knowledgeIds;
    @Schema(description = "备注")
    private Object note;
}
