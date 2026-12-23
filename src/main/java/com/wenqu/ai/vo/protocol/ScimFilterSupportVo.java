package com.wenqu.ai.vo.protocol;

import io.swagger.v3.oas.annotations.media.Schema;

/** SCIM filter 能力声明。 */
@Schema(description = "SCIM filter 能力声明。")
public record ScimFilterSupportVo(
        @Schema(description = "是否支持")
        boolean supported,
        @Schema(description = "最大结果数")
        int maxResults
) {
}
