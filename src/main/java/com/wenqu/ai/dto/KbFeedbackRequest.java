package com.wenqu.ai.dto;

import lombok.Data;

import java.util.LinkedHashMap;
import java.util.Map;

/** 知识库引用反馈请求（库内反馈与对话反馈同形）。 */
@Data
public class KbFeedbackRequest {
    private String knowledgeId;
    private String docId;
    private String question;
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
