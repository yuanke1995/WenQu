package com.wenqu.ai.vo.agenteval;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Map;

/** 运行详情（运行行 + 逐条结果 + 进度 + 期望引用标题对照）。 */
@Schema(description = "运行详情（运行行 + 逐条结果 + 进度 + 期望引用标题对照）")
public record AgentEvalRunDetailVo(
        @Schema(description = "运行实体")
        AgentEvalRunVo run,
        @Schema(description = "逐条评测结果")
        List<AgentEvalResultVo> results,
        @Schema(description = "已完成条数")
        int done,
        @Schema(description = "是否仍在运行")
        boolean running,
        @Schema(description = "期望引用 ID → 标题对照（失败展开时显示书名而非裸 ID）")
        Map<String, String> refTitles) {
}
