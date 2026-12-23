package com.wenqu.ai.vo.protocol;

import java.util.List;
import com.fasterxml.jackson.annotation.JsonProperty;

/** SCIM 列表响应（Resources 键按 RFC 7644 大写）。 */
public record ScimListVo<T>(
        List<String> schemas,
        int startIndex,
        int itemsPerPage,
        int totalResults,
        @JsonProperty("Resources") List<T> resources) {
}
