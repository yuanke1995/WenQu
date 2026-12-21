package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import com.alibaba.fastjson2.JSONObject;
import com.fasterxml.jackson.annotation.JsonAnySetter;

import java.util.LinkedHashMap;
import java.util.Map;

/** 从会话采样生成评测用例请求。 */
@Schema(description = "从会话采样生成评测用例请求（原始 JSON）")
public class AgentEvalGenerateRequest {
    private final Map<String, Object> values = new LinkedHashMap<>();

    @JsonAnySetter
    public void put(String key, Object value) {
        values.put(key, value);
    }

    public JSONObject toJson() {
        return new JSONObject(values);
    }

    public void setCount(Object v) { values.put("count", v); }

    public void setOnlyBad(Object v) { values.put("onlyBad", v); }
}
