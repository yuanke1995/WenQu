package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import com.fasterxml.jackson.annotation.JsonSetter;

/** 清空通知请求（未提供 scope 时按 all 处理，保留显式 null 的原语义）。 */
@Schema(description = "清空通知请求")
public class NotificationClearRequest {
    @Schema(description = "清空范围：all=全部 read=仅已读")
    private Object scope;
    @Schema(description = "请求体中是否显式出现 scope 键")
    private boolean scopePresent;

    public Object getScope() { return scope; }

    @JsonSetter("scope")
    public void setScope(Object scope) {
        this.scope = scope;
        this.scopePresent = true;
    }

    public String effectiveScope() {
        if (!scopePresent){ return "all"; }
        return String.valueOf(scope);
    }
}
