package com.wenqu.ai.vo.protocol;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** SCIM 错误响应。 */
@Schema(description = "SCIM 错误响应。")
public record ScimErrorVo(
        @Schema(description = "schema 列表")
        List<String> schemas,
        @Schema(description = "状态")
        String status,
        @Schema(description = "detail")
        String detail
) {
}
