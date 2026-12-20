package com.wenqu.ai.vo.apikey;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

/** 能力范围目录。 */
@Schema(description = "能力范围目录")
public record ApiKeyScopesVo(
        @Schema(description = "全部可选范围") List<String> all,
        @Schema(description = "默认范围集")
        @JsonProperty("default") List<String> defaultScopes,
        @Schema(description = "各范围覆盖的端点（键=范围名）") Map<String, List<String>> endpoints) {
}
