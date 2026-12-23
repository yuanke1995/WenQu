package com.wenqu.ai.vo.protocol;

import java.util.List;

/** 开放运行产物清单。 */
public record OpenRunArtifactsVo(String runId, int count, List<OpenRunArtifactVo> artifacts) {
}
