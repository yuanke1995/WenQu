package com.wenqu.ai.vo.protocol;

import java.util.List;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;

/** SCIM 列表响应（Resources 键按 RFC 7644 大写）。 */
@Schema(description = "SCIM 列表响应")
public record ScimListVo<T>(
        @Schema(description = "schema 列表")
        List<String> schemas,
        @Schema(description = "起始索引")
        int startIndex,
        @Schema(description = "本页条数")
        int itemsPerPage,
        @Schema(description = "总数")
        int totalResults,
        @JsonProperty("Resources")
        @Schema(description = "资源列表")
        List<T> resources) {
}
