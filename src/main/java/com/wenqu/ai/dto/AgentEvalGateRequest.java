package com.wenqu.ai.dto;

import java.util.LinkedHashMap;
import java.util.Map;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;

/** 智能体保存前门禁检查请求（保存 payload 原样透传）。 */
@Schema(description = "保存前门禁检查请求（body = 智能体保存 payload 原样透传）")
public class AgentEvalGateRequest {
    private final Map<String, Object> values = new LinkedHashMap<>();

    @JsonAnySetter
    public void put(String key, Object value) {
        values.put(key, value);
    }

    public Map<String, Object> toMap() {
        return values;
    }
}
