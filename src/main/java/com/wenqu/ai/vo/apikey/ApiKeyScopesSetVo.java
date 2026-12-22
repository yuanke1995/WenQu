package com.wenqu.ai.vo.apikey;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 修改能力范围的结果。 */
@Schema(description = "修改 API Key 能力范围的结果")
public record ApiKeyScopesSetVo(
        @Schema(description = "Key ID") String id,
        @Schema(description = "生效的能力范围（空=默认集）") List<String> scopes) {
}
