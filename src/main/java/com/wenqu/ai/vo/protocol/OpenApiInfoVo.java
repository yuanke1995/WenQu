package com.wenqu.ai.vo.protocol;

import io.swagger.v3.oas.annotations.media.Schema;

/** OpenAPI info 区块。 */
@Schema(description = "OpenAPI info 区块。")
public record OpenApiInfoVo(
        @Schema(description = "标题")
        String title,
        @Schema(description = "版本")
        String version,
        @Schema(description = "描述")
        String description
) {
}
