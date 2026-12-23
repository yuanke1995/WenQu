package com.wenqu.ai.vo.protocol;

import io.swagger.v3.oas.annotations.media.Schema;

/** SCIM bulk 能力声明。 */
@Schema(description = "SCIM bulk 能力声明。")
public record ScimBulkSupportVo(
        @Schema(description = "是否支持")
        boolean supported,
        @Schema(description = "最大操作数")
        int maxOperations,
        @Schema(description = "最大载荷")
        int maxPayloadSize
) {
}
