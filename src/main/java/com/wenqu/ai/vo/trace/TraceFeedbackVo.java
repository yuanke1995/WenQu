package com.wenqu.ai.vo.trace;

import io.swagger.v3.oas.annotations.media.Schema;

/** 对话型详情里的用户反馈。 */
@Schema(description = "对话型详情里的用户反馈")
public record TraceFeedbackVo(
        @Schema(description = "评分：1=赞 0=踩") Integer rating,
        @Schema(description = "反馈文字（未填写为空串）") String text) {
}
