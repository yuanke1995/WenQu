package com.wenqu.ai.dto;

import java.util.LinkedHashMap;
import java.util.Map;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;

/** 定时任务创建/修改/批量操作请求（保留字段是否出现，兼容原有 Map 语义）。 */
@Schema(description = "定时任务新建/更新请求")
public class ScheduledJobRequest {
    private final Map<String, Object> values = new LinkedHashMap<>();

    @JsonAnySetter
    public void put(String key, Object value) {
        values.put(key, value);
    }

    public Map<String, Object> toMap() {
        return values;
    }

    public void setName(Object v) { values.put("name", v); }

    public void setPrompt(Object v) { values.put("prompt", v); }

    public void setWorkspaceId(Object v) { values.put("workspaceId", v); }

    public void setCron(Object v) { values.put("cron", v); }

    public void setTimezone(Object v) { values.put("timezone", v); }

    public void setAgentId(Object v) { values.put("agentId", v); }

    public void setModelRef(Object v) { values.put("modelRef", v); }

    public void setNotifyOn(Object v) { values.put("notifyOn", v); }

    public void setMaxRetries(Object v) { values.put("maxRetries", v); }

    public void setRetryIntervalSec(Object v) { values.put("retryIntervalSec", v); }

    public void setTimeoutSec(Object v) { values.put("timeoutSec", v); }

    public void setEndAt(Object v) { values.put("endAt", v); }

    public void setDeepThink(Object v) { values.put("deepThink", v); }

    public void setEnabled(Object v) { values.put("enabled", v); }

    public void setIds(Object v) { values.put("ids", v); }
}
