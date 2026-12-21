package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import com.fasterxml.jackson.annotation.JsonAnySetter;

import java.util.LinkedHashMap;
import java.util.Map;

/** 智能体评测套件设置请求（保留字段出现语义）。 */
@Schema(description = "评测套件设置请求（原始 JSON，按出现字段更新）")
public class AgentEvalSuiteRequest {
    private final Map<String, Object> values = new LinkedHashMap<>();

    @JsonAnySetter
    public void put(String key, Object value) {
        values.put(key, value);
    }

    public Map<String, Object> toMap() {
        return values;
    }

    public void setName(Object v) { values.put("name", v); }

    public void setThresholdRate(Object v) { values.put("thresholdRate", v); }

    public void setPassScore(Object v) { values.put("passScore", v); }

    public void setEnabled(Object v) { values.put("enabled", v); }
}
