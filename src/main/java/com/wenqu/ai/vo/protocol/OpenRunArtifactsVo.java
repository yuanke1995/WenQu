package com.wenqu.ai.vo.protocol;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 开放运行产物清单。 */
@Schema(description = "开放运行产物清单。")
public record OpenRunArtifactsVo(
        @Schema(description = "运行 ID")
        String runId,
        @Schema(description = "count")
        int count,
        @Schema(description = "artifacts")
        List<OpenRunArtifactVo> artifacts
) {
}
