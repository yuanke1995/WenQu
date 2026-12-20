package com.wenqu.ai.dto;

import lombok.Data;

import java.util.LinkedHashMap;
import java.util.Map;

/** 知识库试检索请求。 */
@Data
public class KbProbeRequest {
    private String query;
    private Object topK;
    private Object rerank;

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("query", query);
        m.put("topK", topK);
        m.put("rerank", rerank);
        return m;
    }
}
