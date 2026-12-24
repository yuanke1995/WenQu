package com.wenqu.ai.vo.session;

import io.swagger.v3.oas.annotations.media.Schema;

/** 会话级知识库检索开关结果。 */
@Schema(description = "会话级知识库检索开关结果")
public record SessionKnowledgeVo(
        @Schema(description = "null=跟随智能体；true=本会话关闭检索")
        Boolean knowledgeDisabled) {
}
