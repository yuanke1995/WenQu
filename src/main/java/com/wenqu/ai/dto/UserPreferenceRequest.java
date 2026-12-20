package com.wenqu.ai.dto;

import lombok.Getter;

/** 设置个人偏好请求（保留字段出现语义：缺省=不修改，空串=清除）。 */
@Getter
public class UserPreferenceRequest {
    private Object defaultModel;
    private Object memoryEnabled;
    private boolean defaultModelPresent;
    private boolean memoryEnabledPresent;

    public void setDefaultModel(Object v) { this.defaultModel = v; this.defaultModelPresent = true; }
    public void setMemoryEnabled(Object v) { this.memoryEnabled = v; this.memoryEnabledPresent = true; }
}
