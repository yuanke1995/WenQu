package com.wenqu.ai.vo.workflow;

import java.time.LocalDateTime;
import io.swagger.v3.oas.annotations.media.Schema;

/** 工作流版本历史行。 */
@Schema(description = "工作流版本历史行")
public record WorkflowVersionVo(
        @Schema(description = "版本号（越大越新）")
        Integer version,
        @Schema(description = "发布说明")
        String note,
        @Schema(description = "发布人 uid")
        String publishedBy,
        @Schema(description = "发布时间")
        LocalDateTime publishedAt,
        @Schema(description = "是否为当前发布版本")
        boolean current) {
}
