package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 智能体评测启动回归请求。 */
@Data
@Schema(description = "启动智能体评测回归请求")
public class AgentEvalRunRequest {
    @Schema(description = "只跑这些用例（空=全部启用的用例）")
    private Object caseIds;
    @Schema(description = "触发方式标签（省略=manual）")
    private Object trigger;
    @Schema(description = "是否允许有副作用的工具（当前仅支持只读，传 true 会被拒绝）")
    private Object allowSideEffects;
    @Schema(description = "按该历史版本快照执行（空=跑线上当前配置）")
    private Object revision;
}
