package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import com.alibaba.fastjson2.JSONObject;
import com.fasterxml.jackson.annotation.JsonAnySetter;

import java.util.LinkedHashMap;
import java.util.Map;

/** 智能体评测用例批量维护请求（动态 payload 保留原 JSON 形状）。 */
@Schema(description = "批量维护评测用例请求（原始 JSON，按 add/update/delete 三段处理）")
public class AgentEvalCasesRequest {
    private final Map<String, Object> values = new LinkedHashMap<>();

    @JsonAnySetter
    public void put(String key, Object value) {
        values.put(key, value);
    }

    public JSONObject toJson() {
        return new JSONObject(values);
    }

    public void setAdd(Object v) { values.put("add", v); }

    public void setUpdate(Object v) { values.put("update", v); }

    public void setDelete(Object v) { values.put("delete", v); }
}
