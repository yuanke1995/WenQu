package com.wenqu.ai.vo.trace;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

/** 对话型详情里的回答消息（全过程视图）。 */
@Schema(description = "对话型详情里的回答消息（全过程视图）")
public record TraceChatMessageVo(
        @Schema(description = "消息 ID") String id,
        @Schema(description = "回答正文") String content,
        @Schema(description = "引用来源（结构由落库 JSON 决定）") List<Object> sources,
        @Schema(description = "工具调用过程（结构由落库 JSON 决定）") List<Object> toolCalls,
        @Schema(description = "Token 用量（结构由落库 JSON 决定）") Map<String, Object> tokens,
        @Schema(description = "回答时间线（结构由落库 JSON 决定）") List<Object> timeline,
        @Schema(description = "当轮智能体名（未使用智能体为 null）") String agentName) {
}
