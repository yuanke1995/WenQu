package com.wenqu.ai.dto;

import lombok.Data;

/** 游客回答反馈请求。 */
@Data
public class ShareFeedbackRequest {
    private String messageId;
    private String visitorId;
    private Object rating;
    private String feedbackText;
}
