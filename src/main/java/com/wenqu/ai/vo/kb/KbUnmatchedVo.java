package com.wenqu.ai.vo.kb;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/** 单库洞察的未命中问题（reason: no_result / low / feedback）。 */
@Schema(description = "单库洞察的未命中问题")
public record KbUnmatchedVo(
        @Schema(description = "问题原文")
        String question,
        @Schema(description = "出现次数")
        long count,
        @Schema(description = "最近一次出现时刻")
        LocalDateTime lastAt,
        @Schema(description = "未命中原因：no_result=检索无结果 low=命中分过低 feedback=用户反馈引用没用")
        String reason) {
}
