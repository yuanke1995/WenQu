package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import com.fasterxml.jackson.annotation.JsonAnySetter;

import java.util.LinkedHashMap;
import java.util.Map;

/** 工作流自动化配置保存请求（保留字段出现语义）。 */
@Schema(description = "工作流自动化配置请求（原始 JSON，按出现字段更新）")
public class WorkflowAutomationRequest {
    private final Map<String, Object> values = new LinkedHashMap<>();

    @JsonAnySetter
    public void put(String key, Object value) {
        values.put(key, value);
    }

    public Map<String, Object> toMap() {
        return values;
    }

    public void setScheduleEnabled(Object v) { values.put("scheduleEnabled", v); }

    public void setCron(Object v) { values.put("cron", v); }

    public void setTimezone(Object v) { values.put("timezone", v); }

    public void setCallbackUrl(Object v) { values.put("callbackUrl", v); }

    public void setCallbackSecret(Object v) { values.put("callbackSecret", v); }
}
