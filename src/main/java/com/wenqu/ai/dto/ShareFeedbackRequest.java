package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 游客回答反馈请求。 */
@Data
@Schema(description = "游客分享会话反馈请求")
public class ShareFeedbackRequest {
    @Schema(description = "被反馈的助手消息 ID")
    private String messageId;
    @Schema(description = "游客标识（须匹配 [a-zA-Z0-9-]{8,64}）")
    private String visitorId;
    @Schema(description = "评价：1=赞 0=踩")
    private Object rating;
    @Schema(description = "文字反馈")
    private String feedbackText;
}
