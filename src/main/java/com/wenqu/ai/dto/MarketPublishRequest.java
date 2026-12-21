package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import com.fasterxml.jackson.annotation.JsonAnySetter;

import java.util.LinkedHashMap;
import java.util.Map;

/** 市场上架请求（保留任意字段原值，兼容 MCP 目录的扩展字段）。 */
@Schema(description = "市场上架请求")
public class MarketPublishRequest {
    private final Map<String, Object> values = new LinkedHashMap<>();

    @JsonAnySetter
    public void put(String key, Object value) {
        values.put(key, value);
    }

    public Map<String, Object> toMap() {
        return values;
    }

    public void setType(Object v) { values.put("type", v); }

    public void setRef(Object v) { values.put("ref", v); }

    public void setSummary(Object v) { values.put("summary", v); }

    public void setDescription(Object v) { values.put("description", v); }

    public void setTags(Object v) { values.put("tags", v); }

    public void setVersion(Object v) { values.put("version", v); }

    public void setReleaseNote(Object v) { values.put("releaseNote", v); }

    public void setName(Object v) { values.put("name", v); }

    public void setUrl(Object v) { values.put("url", v); }

    public void setMcpType(Object v) { values.put("mcpType", v); }

    public void setRequiresAuth(Object v) { values.put("requiresAuth", v); }
}
