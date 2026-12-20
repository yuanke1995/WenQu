package com.wenqu.ai.dto;
import com.fasterxml.jackson.annotation.JsonSetter;
/** 清空通知请求（未提供 scope 时按 all 处理，保留显式 null 的原语义）。 */
public class NotificationClearRequest {
    private Object scope;
    private boolean scopePresent;

    public Object getScope() { return scope; }

    @JsonSetter("scope")
    public void setScope(Object scope) {
        this.scope = scope;
        this.scopePresent = true;
    }

    public String effectiveScope() {
        if (!scopePresent) return "all";
        return String.valueOf(scope);
    }
}
