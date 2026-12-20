package com.wenqu.ai.vo.kb;

/** 单库洞察的问答覆盖率。 */
public record KbCoverageVo(long questions, long withHit, double rate) {
}
