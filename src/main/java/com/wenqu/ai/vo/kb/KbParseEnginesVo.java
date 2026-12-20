package com.wenqu.ai.vo.kb;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 解析引擎清单。 */
@Schema(description = "版面解析引擎清单")
public record KbParseEnginesVo(
        @Schema(description = "各引擎可用状态")
        List<KbParseEngineVo> engines) {
}
