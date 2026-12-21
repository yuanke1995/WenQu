package com.wenqu.ai.vo.agenteval;

import io.swagger.v3.oas.annotations.media.Schema;
import com.wenqu.ai.model.AgentEvalSuite;

import java.time.LocalDateTime;

/** 评测套件视图。 */
@Schema(description = "评测套件视图")
public record AgentEvalSuiteVo(
        @Schema(description = "套件 ID")
        String id,
        @Schema(description = "所属智能体 ID")
        String agentId,
        @Schema(description = "套件名称")
        String name,
        @Schema(description = "通过率门槛百分比（低于它即门禁不通过）")
        Double thresholdRate,
        @Schema(description = "单条用例通过分门槛（0~100）")
        Double passScore,
        @Schema(description = "是否启用：1=是 0=否")
        Integer enabled,
        @Schema(description = "创建人 uid")
        String createdBy,
        @Schema(description = "创建时间")
        LocalDateTime createTime,
        @Schema(description = "更新时间")
        LocalDateTime updateTime) {

    public static AgentEvalSuiteVo from(AgentEvalSuite s) {
        if (s == null){ return null; }
        return new AgentEvalSuiteVo(s.getId(), s.getAgentId(), s.getName(), s.getThresholdRate(),
                s.getPassScore(), s.getEnabled(), s.getCreatedBy(), s.getCreateTime(), s.getUpdateTime());
    }
}
