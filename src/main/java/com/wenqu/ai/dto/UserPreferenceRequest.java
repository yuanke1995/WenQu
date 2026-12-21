package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Getter;

/** 设置个人偏好请求（保留字段出现语义：缺省=不修改，空串=清除）。 */
@Getter
@Schema(description = "个人偏好请求")
public class UserPreferenceRequest {
    @Schema(description = "个人默认聊天模型引用（空串=清除）")
    private Object defaultModel;
    @Schema(description = "是否启用长期记忆")
    private Object memoryEnabled;
    @Schema(description = "请求体中是否显式出现 defaultModel 键")
    private boolean defaultModelPresent;
    @Schema(description = "请求体中是否显式出现 memoryEnabled 键")
    private boolean memoryEnabledPresent;

    public void setDefaultModel(Object v) { this.defaultModel = v;
    this.defaultModelPresent = true;
    }

    public void setMemoryEnabled(Object v) { this.memoryEnabled = v;
    this.memoryEnabledPresent = true;
    }
}
