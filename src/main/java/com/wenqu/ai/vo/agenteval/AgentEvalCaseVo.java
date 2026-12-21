package com.wenqu.ai.vo.agenteval;

import io.swagger.v3.oas.annotations.media.Schema;
import com.wenqu.ai.model.AgentEvalCase;

import java.time.LocalDateTime;

/** 评测用例视图。 */
@Schema(description = "评测用例视图")
public record AgentEvalCaseVo(
        @Schema(description = "用例 ID")
        String id,
        @Schema(description = "所属套件 ID")
        String suiteId,
        @Schema(description = "所属智能体 ID")
        String agentId,
        @Schema(description = "问题原文")
        String question,
        @Schema(description = "期望命中的知识块 ID（逗号分隔）")
        String expectedKnowledgeIds,
        @Schema(description = "期望命中的文档 ID（逗号分隔）")
        String expectedDocIds,
        @Schema(description = "期望调用的工具名（逗号分隔；空=不限）")
        String expectedTools,
        @Schema(description = "评判方式（空=跟随套件默认）")
        String judgeMode,
        @Schema(description = "备注")
        String note,
        @Schema(description = "标签（逗号分隔）")
        String tags,
        @Schema(description = "来源：manual=手工 session=会话采样")
        String source,
        @Schema(description = "复核状态：pending=待复核 approved=已采纳")
        String reviewStatus,
        @Schema(description = "采样来源快照 JSON（会话/消息/原回答；手工用例为空）")
        String origin,
        @Schema(description = "是否启用：1=是 0=否")
        Integer enabled,
        @Schema(description = "创建时间")
        LocalDateTime createTime,
        @Schema(description = "更新时间")
        LocalDateTime updateTime) {

    public static AgentEvalCaseVo from(AgentEvalCase c) {
        if (c == null){ return null; }
        return new AgentEvalCaseVo(c.getId(), c.getSuiteId(), c.getAgentId(), c.getQuestion(),
                c.getExpectedKnowledgeIds(), c.getExpectedDocIds(), c.getExpectedTools(), c.getJudgeMode(),
                c.getNote(), c.getTags(), c.getSource(), c.getReviewStatus(), c.getOrigin(), c.getEnabled(),
                c.getCreateTime(), c.getUpdateTime());
    }
}
