package com.wenqu.ai.dto;
import lombok.Data;
/** 回答反馈请求。 */
@Data
public class QaFeedbackRequest {
    private Object messageId;
    private Object rating;
    private Object feedbackText;
}
