package com.wenqu.ai.vo.protocol;

import java.util.List;
import com.fasterxml.jackson.annotation.JsonProperty;

/** SCIM Schemas / ResourceTypes 列表响应（Resources 大写）。 */
public record ScimSchemaListVo(
        int itemsPerPage,
        int totalResults,
        int startIndex,
        @JsonProperty("Resources") List<ScimSchemaResourceVo> resources) {
}
