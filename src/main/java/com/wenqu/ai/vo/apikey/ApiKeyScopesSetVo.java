package com.wenqu.ai.vo.apikey;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 修改能力范围的结果。 */
@Schema(description = "修改 API Key 能力范围的结果")
public record ApiKeyScopesSetVo(
        @Schema(description = "Key ID") String id,
        @Schema(description = "生效的能力范围（空=默认集）") List<String> scopes) {
}
