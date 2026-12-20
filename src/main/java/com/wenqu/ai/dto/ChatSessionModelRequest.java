package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Getter;

/** 会话级模型覆盖请求（保留 model 字段出现语义：缺省=不改，null/空=清除覆盖）。 */
@Getter
@Schema(description = "会话级模型覆盖请求")
public class ChatSessionModelRequest {
    @Schema(description = "模型引用 providerId/modelId（空串=清除覆盖，回到跟随默认）")
    private Object model;
    @Schema(description = "请求体中是否显式出现 model 键（区分「未传」与「传空清除」）")
    private boolean modelPresent;

    public void setModel(Object model) {
        this.model = model;
        this.modelPresent = true;
    }
}
