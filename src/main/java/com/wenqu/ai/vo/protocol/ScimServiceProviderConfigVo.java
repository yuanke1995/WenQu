package com.wenqu.ai.vo.protocol;

import java.util.List;

/** GET /ServiceProviderConfig 响应。 */
public record ScimServiceProviderConfigVo(
        ScimSupportVo patch,
        ScimFilterSupportVo filter,
        ScimBulkSupportVo bulk,
        ScimSupportVo etag,
        List<ScimAuthSchemeVo> authenticationSchemes) {
}
