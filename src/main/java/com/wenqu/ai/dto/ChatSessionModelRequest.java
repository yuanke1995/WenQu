package com.wenqu.ai.dto;

import lombok.Getter;

/** 会话级模型覆盖请求（保留 model 字段出现语义：缺省=不改，null/空=清除覆盖）。 */
@Getter
public class ChatSessionModelRequest {
    private Object model;
    private boolean modelPresent;

    public void setModel(Object model) {
        this.model = model;
        this.modelPresent = true;
    }
}
