package com.wenqu.ai.vo.protocol;

import io.swagger.v3.oas.annotations.media.Schema;

/** OpenAPI servers 条目。 */
@Schema(description = "OpenAPI servers 条目。")
public record OpenApiServerVo(
        @Schema(description = "地址")
        String url
) {
}
