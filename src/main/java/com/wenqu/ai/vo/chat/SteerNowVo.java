package com.wenqu.ai.vo.chat;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 「立即发送」排队插话的结果。
 * <p>成功时只回 {@code accepted/reason}；项已不是排队态时额外带 {@code status}，故按非空下发。
 */
@Schema(description = "立即发送排队插话的结果")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SteerNowVo(
        @Schema(description = "是否已送达") boolean accepted,
        @Schema(description = "未送达原因：noLiveRun=这一轮已收尾 / notFound=条目不存在 / notPending=已送出或已丢弃")
        String reason,
        @Schema(description = "条目当前状态（仅 notPending 时返回）") String status) {
}
