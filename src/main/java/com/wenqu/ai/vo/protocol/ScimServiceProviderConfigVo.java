package com.wenqu.ai.vo.protocol;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** GET /ServiceProviderConfig 响应。 */
@Schema(description = "GET /ServiceProviderConfig 响应。")
public record ScimServiceProviderConfigVo(
        @Schema(description = "PATCH 支持")
        ScimSupportVo patch,
        @Schema(description = "过滤支持")
        ScimFilterSupportVo filter,
        @Schema(description = "批量支持")
        ScimBulkSupportVo bulk,
        @Schema(description = "ETag 支持")
        ScimSupportVo etag,
        @Schema(description = "认证方式")
        List<ScimAuthSchemeVo> authenticationSchemes
) {
}
