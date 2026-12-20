package com.wenqu.ai.vo.workflow;

import io.swagger.v3.oas.annotations.media.Schema;
import com.fasterxml.jackson.annotation.JsonInclude;

/** 新建/更新/导入/删除/委派转换后的工作流摘要（删除只带 id，name 省略）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "新建/更新/导入/删除/委派转换后的工作流摘要（删除只带 id）")
public record WorkflowBriefVo(
        @Schema(description = "工作流 ID")
        String id,
        @Schema(description = "工作流名称（删除时不返回）")
        String name) {
}
