package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 会话级知识库检索开关请求：true=本会话关闭检索；false/null=清除，跟随智能体。 */
@Schema(description = "会话级知识库检索开关请求")
@Data
public class ChatSessionKnowledgeRequest {
    @Schema(description = "true=关闭检索；false/null=清除（跟随智能体）")
    private Boolean knowledgeDisabled;
}
