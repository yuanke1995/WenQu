package com.wenqu.ai.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;

import java.util.LinkedHashMap;
import java.util.Map;

/** 保存配置请求：分组 → (键 → 值)。 */
public class ConfigUpdateRequest {
    private final Map<String, Map<String, String>> groups = new LinkedHashMap<>();

    @JsonAnySetter
    public void put(String group, Map<String, String> values) {
        groups.put(group, values);
    }

    public Map<String, Map<String, String>> toMap() {
        return groups;
    }
}
