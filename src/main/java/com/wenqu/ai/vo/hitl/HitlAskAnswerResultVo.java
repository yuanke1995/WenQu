package com.wenqu.ai.vo.hitl;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 提问卡作答结果。
 * <p>{@code continued=true} 表示这张卡的前台等待已结束，答案将作为一条用户消息送达——
 * 前端据此走「继续对话」而非「回灌工具调用」。
 */
@Schema(description = "提问卡作答结果")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record HitlAskAnswerResultVo(
        @Schema(description = "是否作为用户消息送达（仅迟到作答时返回 true）") Boolean continued,
        @Schema(description = "结果文案") String msg) {
}
