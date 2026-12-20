package com.wenqu.ai.vo.kb;

import java.time.LocalDateTime;

/** 单库洞察的未命中问题（reason: no_result / low / feedback）。 */
public record KbUnmatchedVo(String question, long count, LocalDateTime lastAt, String reason) {
}
