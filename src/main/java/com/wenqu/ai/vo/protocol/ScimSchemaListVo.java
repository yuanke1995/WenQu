package com.wenqu.ai.vo.protocol;

import java.util.List;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;

/** SCIM Schemas / ResourceTypes 列表响应（Resources 大写）。 */
@Schema(description = "SCIM Schemas / ResourceTypes 列表响应（Resources 大写）。")
public record ScimSchemaListVo(
        @Schema(description = "本页条数")
        int itemsPerPage,
        @Schema(description = "总数")
        int totalResults,
        @Schema(description = "起始索引")
        int startIndex,
        @JsonProperty("Resources")
        @Schema(description = "资源列表")
        List<ScimSchemaResourceVo> resources
) {
}
