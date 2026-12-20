package com.wenqu.ai.vo.workflow;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 新建/更新/导入/删除/委派转换后的工作流摘要（删除只带 id，name 省略）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record WorkflowBriefVo(String id, String name) {
}
