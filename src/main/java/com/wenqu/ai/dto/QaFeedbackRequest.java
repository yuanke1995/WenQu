package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 回答反馈请求。 */
@Data
@Schema(description = "问答反馈请求")
public class QaFeedbackRequest {
    @Schema(description = "被反馈的助手消息 ID")
    private Object messageId;
    @Schema(description = "评价：1=赞 0=踩")
    private Object rating;
    @Schema(description = "文字反馈")
    private Object feedbackText;
}
