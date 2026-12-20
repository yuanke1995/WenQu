package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

import java.util.LinkedHashMap;
import java.util.Map;

/** 知识库引用反馈请求（库内反馈与对话反馈同形）。 */
@Data
@Schema(description = "引用反馈请求")
public class KbFeedbackRequest {
    @Schema(description = "知识块 ID")
    private String knowledgeId;
    @Schema(description = "文档 ID")
    private String docId;
    @Schema(description = "相关的问题（可空）")
    private String question;
    @Schema(description = "是否有用：true=有用 false=没用")
    private Object useful;

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("knowledgeId", knowledgeId);
        m.put("docId", docId);
        m.put("question", question);
        m.put("useful", useful);
        return m;
    }
}
