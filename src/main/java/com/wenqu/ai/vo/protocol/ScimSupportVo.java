package com.wenqu.ai.vo.protocol;

import io.swagger.v3.oas.annotations.media.Schema;

/** SCIM 能力项 {supported}。 */
@Schema(description = "SCIM 能力项 {supported}。")
public record ScimSupportVo(
        @Schema(description = "是否支持")
        boolean supported
) {
}
