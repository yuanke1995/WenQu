package com.wenqu.ai.vo.ops;

import io.swagger.v3.oas.annotations.media.Schema;

/** 一个已注册的工具。 */
@Schema(description = "已注册工具")
public record ToolInventoryToolVo(
        @Schema(description = "工具名（与 @Tool 方法名一致）") String name,
        @Schema(description = "中文展示名") String label,
        @Schema(description = "模型可见的工具说明") String description,
        @Schema(description = "是否有副作用（需审批）") boolean sensitive,
        @Schema(description = "副作用等级：read / write / external 等") String sideEffect) {
}
