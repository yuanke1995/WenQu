package com.wenqu.ai.vo.workflow;

import io.swagger.v3.oas.annotations.media.Schema;

/** 发布结果。 */
@Schema(description = "发布结果")
public record WorkflowPublishVo(
        @Schema(description = "工作流 ID")
        String id,
        @Schema(description = "新发布的版本号（递增）")
        int version,
        @Schema(description = "发布时刻")
        String publishedAt,
        @Schema(description = "发布后的工作流状态（published）")
        String status) {
}
