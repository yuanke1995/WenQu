package com.wenqu.ai.vo.agenteval;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 运行历史分页。 */
@Schema(description = "运行历史分页")
public record AgentEvalRunPageVo(
        @Schema(description = "总条数")
        long total,
        @Schema(description = "页码（从 1 起）")
        int page,
        @Schema(description = "每页条数（上限 100）")
        int size,
        @Schema(description = "本页运行")
        List<AgentEvalRunVo> rows) {
}
