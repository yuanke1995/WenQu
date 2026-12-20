package com.wenqu.ai.vo.ops;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 工具族（工具清单分组）。 */
@Schema(description = "工具族（按族分组的工具清单）")
public record ToolInventoryGroupVo(
        @Schema(description = "工具族编码") String family,
        @Schema(description = "工具族显示名") String familyLabel,
        @Schema(description = "该族的全局开关配置键（null=无独立开关）") String globalKey,
        @Schema(description = "该族当前是否可用（总闸 × 族开关）") boolean enabled,
        @Schema(description = "族内工具") List<ToolInventoryToolVo> tools) {
}
