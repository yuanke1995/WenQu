package com.wenqu.ai.vo.kb;

import io.swagger.v3.oas.annotations.media.Schema;

/** 绑定了该知识库的智能体（bindingKind=绑定方式）。 */
@Schema(description = "绑定了该知识库的智能体")
public record KbAgentRefVo(
        @Schema(description = "智能体 ID")
        String id,
        @Schema(description = "智能体名称")
        String name,
        @Schema(description = "图标（wenqu=品牌标 / emoji / 空=默认）")
        String icon,
        @Schema(description = "描述")
        String description,
        @Schema(description = "是否内置「问渠」：1=是 0=否")
        Integer isBuiltin,
        @Schema(description = "绑定方式：bound=显式绑定 default=内置「问渠」的动态范围")
        String bindingKind) {
}
